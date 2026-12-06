package com.orhan.cadviewer

import android.graphics.Bitmap
import android.opengl.GLES30.*
import android.opengl.GLSurfaceView
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.opengles.GL10
import kotlin.math.max
import kotlin.math.sqrt

/** Çizicinin bir kare için ihtiyaç duyduğu durumun anlık kopyası (UI iş parçacığında hazırlanır). */
class FrameState(
    val cam: Camera,
    val visible: BooleanArray,
    val ghost: BooleanArray?,          // true: saydam çizilecek
    val selected: Int,
    val hlFaces: FloatArray?,
    val hlLines: FloatArray?,
    val hlPoints: FloatArray?,
    val pending: FloatArray?,           // ölçümde ilk seçim (noktalar)
    val clip: DoubleArray?,
    val showEdges: Boolean,
    val interacting: Boolean,
    val loupe: FloatArray? = null,     // büyüteç: parmak konumu (piksel)
    val offsets: FloatArray? = null,   // patlatılmış görünüm ötelemeleri
)

class CadRenderer(private val onUploaded: (CadModel) -> Unit) : GLSurfaceView.Renderer {

    private class PartGL(
        val vao: Int, val idxCount: Int, val buffers: IntArray,
        val edgeVao: Int, val edgeCount: Int,
    )

    @Volatile var state: FrameState? = null
    @Volatile var captureCallback: ((Bitmap) -> Unit)? = null
    @Volatile var frameCount = 0L
    @Volatile var framesSinceUpload = 0L
    @Volatile var lastDrawn = 0

    private var model: CadModel? = null
    private var pendingModel: CadModel? = null
    private val parts = ArrayList<PartGL?>()
    var width = 1; private set
    var height = 1; private set

    private var meshProg = 0
    private var lineProg = 0
    private var bgProg = 0
    private var bgVao = 0
    private var hlVao = 0
    private var hlVbo = 0

    // uniform konumları
    private var uVP = 0; private var uM = 0; private var uV = 0; private var uOverride = 0; private var uAlpha = 0
    private var uHighlight = 0; private var uClip = 0; private var uClipOn = 0; private var uOrtho = 0
    private var lMVP = 0; private var lColor = 0; private var lPointSize = 0; private var lM = 0; private var lClip = 0
    private var lClipOn = 0; private var lRound = 0

    private val view = FloatArray(16)
    private val proj = FloatArray(16)
    private val vp = FloatArray(16)
    private val identity = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }

    fun setModel(m: CadModel?) {
        synchronized(this) { pendingModel = m ?: EMPTY }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        meshProg = program(MESH_VS, MESH_FS)
        uVP = glGetUniformLocation(meshProg, "uVP"); uM = glGetUniformLocation(meshProg, "uM"); uV = glGetUniformLocation(meshProg, "uV")
        uOverride = glGetUniformLocation(meshProg, "uOverride"); uAlpha = glGetUniformLocation(meshProg, "uAlpha")
        uHighlight = glGetUniformLocation(meshProg, "uHighlight"); uClip = glGetUniformLocation(meshProg, "uClip")
        uClipOn = glGetUniformLocation(meshProg, "uClipOn"); uOrtho = glGetUniformLocation(meshProg, "uOrtho")
        lineProg = program(LINE_VS, LINE_FS)
        lMVP = glGetUniformLocation(lineProg, "uMVP"); lColor = glGetUniformLocation(lineProg, "uColor")
        lPointSize = glGetUniformLocation(lineProg, "uPointSize"); lM = glGetUniformLocation(lineProg, "uM")
        lClip = glGetUniformLocation(lineProg, "uClip"); lClipOn = glGetUniformLocation(lineProg, "uClipOn")
        lRound = glGetUniformLocation(lineProg, "uRound")
        bgProg = program(BG_VS, BG_FS)
        val a = IntArray(1)
        glGenVertexArrays(1, a, 0); bgVao = a[0]
        glGenVertexArrays(1, a, 0); hlVao = a[0]
        glGenBuffers(1, a, 0); hlVbo = a[0]
        // Bağlam yeniden oluşturulduysa parçaları tekrar yükle
        synchronized(this) {
            parts.clear()
            if (model != null && pendingModel == null) pendingModel = model
            model = null
        }
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = max(1, w); height = max(1, h)
        glViewport(0, 0, width, height)
    }

    private fun uploadPending() {
        val pm: CadModel
        synchronized(this) { pm = pendingModel ?: return; pendingModel = null }
        // eski arabellekleri sil
        for (p in parts) if (p != null) {
            glDeleteBuffers(p.buffers.size, p.buffers, 0)
            glDeleteVertexArrays(2, intArrayOf(p.vao, p.edgeVao), 0)
        }
        parts.clear()
        if (pm === EMPTY) { model = null; return }
        val h = pm.handle
        for (i in pm.parts.indices) {
            val pos = NativeCore.partBuffer(h, i, 0)
            val nrm = NativeCore.partBuffer(h, i, 1)
            val col = NativeCore.partBuffer(h, i, 2)
            val idx = NativeCore.partBuffer(h, i, 3)
            val edg = NativeCore.partBuffer(h, i, 4)
            val bufs = IntArray(5)
            glGenBuffers(5, bufs, 0)
            val va = IntArray(2)
            glGenVertexArrays(2, va, 0)
            var idxCount = 0
            if (pos != null && idx != null) {
                glBindVertexArray(va[0])
                glBindBuffer(GL_ARRAY_BUFFER, bufs[0])
                glBufferData(GL_ARRAY_BUFFER, pos.capacity(), pos.order(ByteOrder.nativeOrder()), GL_STATIC_DRAW)
                glEnableVertexAttribArray(0)
                glVertexAttribPointer(0, 3, GL_FLOAT, false, 12, 0)
                if (nrm != null) {
                    glBindBuffer(GL_ARRAY_BUFFER, bufs[1])
                    glBufferData(GL_ARRAY_BUFFER, nrm.capacity(), nrm.order(ByteOrder.nativeOrder()), GL_STATIC_DRAW)
                    glEnableVertexAttribArray(1)
                    glVertexAttribPointer(1, 3, GL_FLOAT, false, 12, 0)
                } else {
                    glDisableVertexAttribArray(1); glVertexAttrib3f(1, 0f, 0f, 1f)
                }
                if (col != null) {
                    glBindBuffer(GL_ARRAY_BUFFER, bufs[2])
                    glBufferData(GL_ARRAY_BUFFER, col.capacity(), col, GL_STATIC_DRAW)
                    glEnableVertexAttribArray(2)
                    glVertexAttribPointer(2, 4, GL_UNSIGNED_BYTE, true, 4, 0)
                } else {
                    glDisableVertexAttribArray(2); glVertexAttrib4f(2, 0.72f, 0.74f, 0.78f, 1f)
                }
                glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, bufs[3])
                glBufferData(GL_ELEMENT_ARRAY_BUFFER, idx.capacity(), idx.order(ByteOrder.nativeOrder()), GL_STATIC_DRAW)
                idxCount = idx.capacity() / 4
                glBindVertexArray(0)
            }
            var edgeCount = 0
            if (edg != null) {
                glBindVertexArray(va[1])
                glBindBuffer(GL_ARRAY_BUFFER, bufs[4])
                glBufferData(GL_ARRAY_BUFFER, edg.capacity(), edg.order(ByteOrder.nativeOrder()), GL_STATIC_DRAW)
                glEnableVertexAttribArray(0)
                glVertexAttribPointer(0, 3, GL_FLOAT, false, 12, 0)
                edgeCount = edg.capacity() / 12
                glBindVertexArray(0)
            }
            glBindBuffer(GL_ARRAY_BUFFER, 0)
            parts.add(PartGL(va[0], idxCount, bufs, va[1], edgeCount))
            // Not: normal/renk kopyaları bellekte tutulur; OpenGL bağlamı kaybolursa yeniden yükleme için gerekir
        }
        model = pm
        framesSinceUpload = 0
        onUploaded(pm)
    }

    override fun onDrawFrame(gl: GL10?) {
        uploadPending()
        frameCount++
        if (model != null) framesSinceUpload++
        glDisable(GL_DEPTH_TEST)
        glDepthMask(true)
        glClearColor(0.12f, 0.13f, 0.15f, 1f)
        glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
        // arka plan degrade
        glUseProgram(bgProg)
        glBindVertexArray(bgVao)
        glDrawArrays(GL_TRIANGLES, 0, 3)
        glBindVertexArray(0)

        val m = model
        val st = state
        if (m != null && st != null && parts.size == m.parts.size) {
            drawModel(m, st, null)
            val lp = st.loupe
            if (lp != null) {
                val r = loupeRect(width, height, lp[0], lp[1])
                val glY = height - r[1] - r[3]
                glEnable(GL_SCISSOR_TEST)
                glScissor(r[0], glY, r[2], r[3])
                glViewport(r[0], glY, r[2], r[3])
                glClearColor(0.16f, 0.17f, 0.2f, 1f)
                glDepthMask(true)
                glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
                // parmak konumunu (NDC) merkeze alıp LOUPE_ZOOM kat büyüt; görüntü oranını koru
                val fx = 2f * lp[0] / width - 1f
                val fy = 1f - 2f * lp[1] / height
                val k = LOUPE_ZOOM
                val sx = k * width.toFloat() / r[2]
                val sy = k * height.toFloat() / r[3]
                val l = FloatArray(16)
                l[0] = sx; l[5] = sy; l[10] = 1f; l[15] = 1f
                l[12] = -sx * fx; l[13] = -sy * fy
                drawModel(m, st, l)
                glDisable(GL_SCISSOR_TEST)
                glViewport(0, 0, width, height)
            }
        }

        val cb = captureCallback
        if (cb != null) {
            captureCallback = null
            cb(readPixels())
        }
    }

    private fun drawModel(m: CadModel, st: FrameState, lens: FloatArray?) {
        val cam = st.cam
        // yakın/uzak düzlemler
        val vis0 = (0 until m.instances.size).filter { st.visible[it] }
        val b = m.bounds(vis0.ifEmpty { m.instances.indices.toList() }) ?: return
        val c = doubleArrayOf((b.first[0] + b.second[0]) / 2, (b.first[1] + b.second[1]) / 2, (b.first[2] + b.second[2]) / 2)
        var r = max(1e-6, V.len(V.sub(b.second, b.first)) / 2)
        st.offsets?.let { o -> var mx = 0.0; for (v in o) mx = max(mx, kotlin.math.abs(v.toDouble())); r += mx * 1.8 }
        val dc = -V.dot(V.sub(c, cam.eye), cam.back)
        var far = dc + r * 1.5
        var near = dc - r * 1.5
        if (cam.ortho) {
            if (far < 1e-6) far = 1.0
        } else {
            far = max(far, r * 1e-3)
            near = max(near, far * 1e-4)
        }
        if (cam.ortho && near > far - 1e-6) near = far - 1.0
        cam.viewMatrix(view)
        cam.projMatrix(proj, width.toDouble() / height, near, far)
        android.opengl.Matrix.multiplyMM(vp, 0, proj, 0, view, 0)
        if (lens != null) {
            val tmp = FloatArray(16)
            android.opengl.Matrix.multiplyMM(tmp, 0, lens, 0, vp, 0)
            System.arraycopy(tmp, 0, vp, 0, 16)
        }

        // Görüş alanı dışındaki parçaları ele (Gribb-Hartmann düzlemleri)
        val planes = FloatArray(24)
        for (p in 0 until 6) {
            val row = p / 2
            val sgn = if (p % 2 == 0) 1f else -1f
            var a = vp[3] + sgn * vp[row]; var b = vp[7] + sgn * vp[4 + row]
            var c = vp[11] + sgn * vp[8 + row]; var dd = vp[15] + sgn * vp[12 + row]
            val l = sqrt(a * a + b * b + c * c).coerceAtLeast(1e-20f)
            a /= l; b /= l; c /= l; dd /= l
            planes[4 * p] = a; planes[4 * p + 1] = b; planes[4 * p + 2] = c; planes[4 * p + 3] = dd
        }
        val sph = m.instSphere
        val offs = st.offsets
        curOffsets = offs
        val vis = vis0.filter { i ->
            var cx = sph[4 * i]; var cy = sph[4 * i + 1]; var cz = sph[4 * i + 2]; val r = sph[4 * i + 3]
            if (offs != null) { cx += offs[3 * i]; cy += offs[3 * i + 1]; cz += offs[3 * i + 2] }
            var inside = true
            for (p in 0 until 6) {
                if (planes[4 * p] * cx + planes[4 * p + 1] * cy + planes[4 * p + 2] * cz + planes[4 * p + 3] < -r) { inside = false; break }
            }
            inside
        }
        lastDrawn = vis.size

        glEnable(GL_DEPTH_TEST)
        glDepthFunc(GL_LEQUAL)
        glDisable(GL_CULL_FACE)
        val clip = st.clip
        val ghost = st.ghost

        // 1) Opak yüzeyler
        glUseProgram(meshProg)
        glUniformMatrix4fv(uVP, 1, false, vp, 0)
        glUniformMatrix4fv(uV, 1, false, view, 0)
        glUniform1i(uOrtho, if (cam.ortho) 1 else 0)
        if (clip != null) {
            glUniform1i(uClipOn, 1)
            glUniform4f(uClip, clip[0].toFloat(), clip[1].toFloat(), clip[2].toFloat(), clip[3].toFloat())
        } else glUniform1i(uClipOn, 0)
        glEnable(GL_POLYGON_OFFSET_FILL)
        glPolygonOffset(1f, 1f)
        glDisable(GL_BLEND)
        for (i in vis) {
            if (ghost != null && ghost[i]) continue
            drawInstance(m, i, 1f, st.selected == i)
        }
        glDisable(GL_POLYGON_OFFSET_FILL)

        // 2) Kenarlar
        val drawEdges = m.is2D || (st.showEdges && !(st.interacting && m.totalSegments > 250_000))
        if (drawEdges) {
            glUseProgram(lineProg)
            setLineClip(clip)
            glUniform1f(lPointSize, 1f)
            glUniform1i(lRound, 0)
            glUniform4f(lColor, 0.06f, 0.07f, 0.08f, 1f)
            glLineWidth(1f)
            val mvp = FloatArray(16)
            for (i in vis) {
                if (ghost != null && ghost[i]) continue
                val p = parts[m.instances[i].part] ?: continue
                if (p.edgeCount == 0) continue
                val mm = modelMatrix(m, i)
                android.opengl.Matrix.multiplyMM(mvp, 0, vp, 0, mm, 0)
                glUniformMatrix4fv(lMVP, 1, false, mvp, 0)
                if (m.is2D) {
                    val c = m.instances[i].color
                    if (st.selected == i) glUniform4f(lColor, 1f, 0.62f, 0.2f, 1f)
                    else if (c != null) glUniform4f(lColor, c[0], c[1], c[2], 1f) else glUniform4f(lColor, 1f, 1f, 1f, 1f)
                    glLineWidth(1.5f)
                }
                glUniformMatrix4fv(lM, 1, false, mm, 0)
                glBindVertexArray(p.edgeVao)
                glDrawArrays(GL_LINES, 0, p.edgeCount)
            }
            glBindVertexArray(0)
        }

        // 3) Saydam (hayalet) parçalar
        if (ghost != null) {
            glUseProgram(meshProg)
            glEnable(GL_BLEND)
            glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA)
            glDepthMask(false)
            for (i in vis) if (ghost[i]) drawInstance(m, i, 0.14f, false)
            glDepthMask(true)
            glDisable(GL_BLEND)
        }

        // 4) Vurgular (seçili yüz/kenar/nokta)
        glUseProgram(lineProg)
        setLineClip(null)
        glUniformMatrix4fv(lMVP, 1, false, vp, 0)
        glUniformMatrix4fv(lM, 1, false, identity, 0)
        glEnable(GL_BLEND)
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA)
        st.hlFaces?.let {
            glEnable(GL_POLYGON_OFFSET_FILL)
            glPolygonOffset(-2f, -2f)
            glUniform4f(lColor, 1f, 0.55f, 0.1f, 0.55f)
            drawRaw(it, GL_TRIANGLES)
            glDisable(GL_POLYGON_OFFSET_FILL)
        }
        glDisable(GL_DEPTH_TEST)
        st.hlLines?.let {
            glLineWidth(4f)
            glUniform4f(lColor, 1f, 0.5f, 0.05f, 1f)
            drawRaw(it, GL_LINES)
            glLineWidth(1f)
        }
        glUniform1i(lRound, 1)
        st.hlPoints?.let {
            glUniform1f(lPointSize, 22f)
            glUniform4f(lColor, 1f, 0.45f, 0.05f, 1f)
            drawRaw(it, GL_POINTS)
        }
        st.pending?.let {
            glUniform1f(lPointSize, 18f)
            glUniform4f(lColor, 0.2f, 0.85f, 1f, 1f)
            drawRaw(it, GL_POINTS)
        }
        glUniform1i(lRound, 0)
        glDisable(GL_BLEND)
    }

    private fun setLineClip(clip: DoubleArray?) {
        if (clip != null) {
            glUniform1i(lClipOn, 1)
            glUniform4f(lClip, clip[0].toFloat(), clip[1].toFloat(), clip[2].toFloat(), clip[3].toFloat())
        } else glUniform1i(lClipOn, 0)
    }

    private var curOffsets: FloatArray? = null
    private val tmpM = FloatArray(16)

    /** Örneğin model matrisi (patlatma ötelemesi dahil) */
    private fun modelMatrix(m: CadModel, i: Int): FloatArray {
        val base = m.instances[i].matrix
        val o = curOffsets ?: return base
        System.arraycopy(base, 0, tmpM, 0, 16)
        tmpM[12] += o[3 * i]; tmpM[13] += o[3 * i + 1]; tmpM[14] += o[3 * i + 2]
        return tmpM
    }

    private fun drawInstance(m: CadModel, i: Int, alpha: Float, selected: Boolean) {
        val inst = m.instances[i]
        val p = parts[inst.part] ?: return
        if (p.idxCount == 0) return
        glUniformMatrix4fv(uM, 1, false, modelMatrix(m, i), 0)
        val c = inst.color
        if (c != null) glUniform4f(uOverride, c[0], c[1], c[2], 1f) else glUniform4f(uOverride, 0f, 0f, 0f, 0f)
        glUniform1f(uAlpha, alpha)
        glUniform1f(uHighlight, if (selected) 1f else 0f)
        glBindVertexArray(p.vao)
        glDrawElements(GL_TRIANGLES, p.idxCount, GL_UNSIGNED_INT, 0)
        glBindVertexArray(0)
    }

    private fun drawRaw(data: FloatArray, mode: Int) {
        if (data.isEmpty()) return
        val fb: FloatBuffer = ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        fb.put(data).position(0)
        glBindVertexArray(hlVao)
        glBindBuffer(GL_ARRAY_BUFFER, hlVbo)
        glBufferData(GL_ARRAY_BUFFER, data.size * 4, fb, GL_DYNAMIC_DRAW)
        glEnableVertexAttribArray(0)
        glVertexAttribPointer(0, 3, GL_FLOAT, false, 12, 0)
        glDrawArrays(mode, 0, data.size / 3)
        glBindVertexArray(0)
        glBindBuffer(GL_ARRAY_BUFFER, 0)
    }

    private fun readPixels(): Bitmap {
        val buf = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
        glReadPixels(0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, buf)
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(buf)
        val mtx = android.graphics.Matrix().apply { preScale(1f, -1f) }
        return Bitmap.createBitmap(bmp, 0, 0, width, height, mtx, false)
    }

    private fun shader(type: Int, src: String): Int {
        val s = glCreateShader(type)
        glShaderSource(s, src)
        glCompileShader(s)
        val ok = IntArray(1)
        glGetShaderiv(s, GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) Log.e("CadRenderer", "Gölgelendirici hatası: " + glGetShaderInfoLog(s))
        return s
    }

    private fun program(vs: String, fs: String): Int {
        val p = glCreateProgram()
        glAttachShader(p, shader(GL_VERTEX_SHADER, vs))
        glAttachShader(p, shader(GL_FRAGMENT_SHADER, fs))
        glLinkProgram(p)
        val ok = IntArray(1)
        glGetProgramiv(p, GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) Log.e("CadRenderer", "Program hatası: " + glGetProgramInfoLog(p))
        return p
    }

    /** 4x MSAA dener, olmazsa normal yapılandırmaya düşer. */
    class ConfigChooser : GLSurfaceView.EGLConfigChooser {
        override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
            val EGL_OPENGL_ES3_BIT = 0x40
            val attempts = listOf(
                intArrayOf(EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8, EGL10.EGL_DEPTH_SIZE, 24,
                    EGL10.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT, EGL10.EGL_SAMPLE_BUFFERS, 1, EGL10.EGL_SAMPLES, 4, EGL10.EGL_NONE),
                intArrayOf(EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8, EGL10.EGL_DEPTH_SIZE, 24,
                    EGL10.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT, EGL10.EGL_NONE),
                intArrayOf(EGL10.EGL_DEPTH_SIZE, 16, EGL10.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT, EGL10.EGL_NONE),
            )
            for (a in attempts) {
                val n = IntArray(1)
                val cfgs = arrayOfNulls<EGLConfig>(1)
                if (egl.eglChooseConfig(display, a, cfgs, 1, n) && n[0] > 0 && cfgs[0] != null) return cfgs[0]!!
            }
            throw IllegalStateException("Uygun OpenGL ES 3 yapılandırması bulunamadı")
        }
    }

    companion object {
        private val EMPTY = CadModel(0, "")
        const val LOUPE_ZOOM = 3f

        /** Büyüteç penceresi [x, y, w, h] (ekran pikseli, üstten). Parmağı kapatmayacak köşeye yerleşir. */
        fun loupeRect(w: Int, h: Int, fx: Float, fy: Float): IntArray {
            val size = (minOf(w, h) * 0.42f).toInt()
            val margin = (minOf(w, h) * 0.03f).toInt()
            val left = fx > w / 2f
            val x = if (left) margin else w - size - margin
            val y = if (fy < size + 2 * margin) h - size - margin else margin
            return intArrayOf(x, y, size, size)
        }

        const val MESH_VS = """#version 300 es
layout(location=0) in vec3 aPos;
layout(location=1) in vec3 aNrm;
layout(location=2) in vec4 aCol;
uniform mat4 uVP; uniform mat4 uM; uniform mat4 uV;
out vec3 vN; out vec4 vC; out vec3 vW; out vec3 vVP;
void main(){
  vec4 w = uM * vec4(aPos, 1.0);
  vW = w.xyz;
  vec4 vp = uV * w;
  vVP = vp.xyz;
  vN = mat3(uV) * mat3(uM) * aNrm;
  vC = aCol;
  gl_Position = uVP * w;
}"""

        const val MESH_FS = """#version 300 es
precision highp float;
in vec3 vN; in vec4 vC; in vec3 vW; in vec3 vVP;
uniform vec4 uOverride; uniform float uAlpha; uniform float uHighlight;
uniform vec4 uClip; uniform int uClipOn; uniform int uOrtho;
out vec4 frag;
void main(){
  if (uClipOn == 1 && dot(vec4(vW, 1.0), uClip) < 0.0) discard;
  vec3 base = uOverride.a > 0.0 ? uOverride.rgb : vC.rgb;
  vec3 n = normalize(vN);
  vec3 v = uOrtho == 1 ? vec3(0.0, 0.0, 1.0) : normalize(-vVP);
  bool backSide = !gl_FrontFacing;
  if (backSide) n = -n;
  float d = abs(dot(n, v));
  vec3 l2 = normalize(vec3(-0.4, 0.8, 0.45));
  float d2 = max(dot(n, l2), 0.0);
  float spec = pow(max(dot(reflect(-v, n), v), 0.0), 64.0) * 0.10;
  vec3 c = base * (0.28 + 0.62 * d + 0.18 * d2) + vec3(spec);
  if (backSide && uClipOn == 1) c = mix(c, vec3(0.85, 0.35, 0.25), 0.6);
  c = mix(c, vec3(1.0, 0.62, 0.2), uHighlight * 0.45);
  frag = vec4(c, uAlpha * vC.a);
}"""

        const val LINE_VS = """#version 300 es
layout(location=0) in vec3 aPos;
uniform mat4 uMVP; uniform mat4 uM; uniform float uPointSize;
out vec3 vW;
void main(){
  vW = (uM * vec4(aPos, 1.0)).xyz;
  gl_Position = uMVP * vec4(aPos, 1.0);
  gl_PointSize = uPointSize;
}"""

        const val LINE_FS = """#version 300 es
precision mediump float;
in vec3 vW;
uniform vec4 uColor; uniform vec4 uClip; uniform int uClipOn; uniform int uRound;
out vec4 frag;
void main(){
  if (uClipOn == 1 && dot(vec4(vW, 1.0), uClip) < 0.0) discard;
  if (uRound == 1) { vec2 c = gl_PointCoord - 0.5; if (dot(c, c) > 0.25) discard; }
  frag = uColor;
}"""

        const val BG_VS = """#version 300 es
out float vY;
void main(){
  vec2 p = vec2((gl_VertexID == 1) ? 3.0 : -1.0, (gl_VertexID == 2) ? 3.0 : -1.0);
  vY = p.y * 0.5 + 0.5;
  gl_Position = vec4(p, 0.0, 1.0);
}"""

        const val BG_FS = """#version 300 es
precision mediump float;
in float vY;
out vec4 frag;
void main(){
  vec3 top = vec3(0.27, 0.30, 0.35);
  vec3 bot = vec3(0.10, 0.11, 0.13);
  frag = vec4(mix(bot, top, clamp(vY, 0.0, 1.0)), 1.0);
}"""
    }
}
