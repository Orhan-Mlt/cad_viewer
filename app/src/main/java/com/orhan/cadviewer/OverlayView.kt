package com.orhan.cadviewer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** OpenGL görüntüsünün üstünde ölçü çizgileri, etiketler ve eksen göstergesi çizer. */
class OverlayView(context: Context) : View(context) {

    var tabProvider: (() -> ViewerTab?)? = null
    var loupeProvider: (() -> FloatArray?)? = null
    /** Vurgulanacak kenar segmentleri ve noktalar (dünya koordinatı, xyz dizileri) */
    var highlightProvider: (() -> Pair<FloatArray?, FloatArray?>?)? = null
    private val hlEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 140, 30); strokeWidth = 5f; strokeCap = Paint.Cap.ROUND }
    private val hlDot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 140, 30) }
    private val hlDotIn = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val loupeFrame = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 154, 60); style = Paint.Style.STROKE; strokeWidth = 3f }
    private val cross = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 230, 80); strokeWidth = 2f }
    private val d = resources.displayMetrics.density

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 196, 60); strokeWidth = 2.2f * d }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 196, 60) }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 13f * d; isFakeBoldText = true }
    private val box = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(205, 20, 22, 26) }
    private val boxStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 196, 60); style = Paint.Style.STROKE; strokeWidth = 1.2f * d }
    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2.5f * d }
    private val axisText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f * d; isFakeBoldText = true }

    init {
        setWillNotDraw(false)
        isClickable = false
        isFocusable = false
    }

    override fun onDraw(canvas: Canvas) {
        val tab = tabProvider?.invoke() ?: return
        val cam = tab.camera
        val w = width; val h = height
        if (w <= 0 || h <= 0) return
        if (tab.model.is2D && tab.model.texts.isNotEmpty()) drawTexts(canvas, tab, w, h)
        highlightProvider?.invoke()?.let { (segs, pts) ->
            hlEdge.strokeWidth = 4.5f * d
            if (segs != null) {
                var k = 0
                while (k + 5 < segs.size) {
                    val a = cam.project(doubleArrayOf(segs[k].toDouble(), segs[k + 1].toDouble(), segs[k + 2].toDouble()), w, h)
                    val b = cam.project(doubleArrayOf(segs[k + 3].toDouble(), segs[k + 4].toDouble(), segs[k + 5].toDouble()), w, h)
                    if (a != null && b != null) canvas.drawLine(a[0], a[1], b[0], b[1], hlEdge)
                    k += 6
                }
            }
            if (pts != null) {
                var k = 0
                while (k + 2 < pts.size) {
                    val a = cam.project(doubleArrayOf(pts[k].toDouble(), pts[k + 1].toDouble(), pts[k + 2].toDouble()), w, h)
                    if (a != null) { canvas.drawCircle(a[0], a[1], 7 * d, hlDot); canvas.drawCircle(a[0], a[1], 3 * d, hlDotIn) }
                    k += 3
                }
            }
        }
        for ((i, m) in tab.measurements.withIndex()) {
            val a = m.p1?.let { cam.project(it, w, h) }
            val b = m.p2?.let { cam.project(it, w, h) }
            var lx: Float; var ly: Float
            if (a != null && b != null) {
                canvas.drawLine(a[0], a[1], b[0], b[1], line)
                canvas.drawCircle(a[0], a[1], 4.5f * d, dot)
                canvas.drawCircle(b[0], b[1], 4.5f * d, dot)
                lx = (a[0] + b[0]) / 2; ly = (a[1] + b[1]) / 2
            } else if (a != null) {
                canvas.drawCircle(a[0], a[1], 4.5f * d, dot)
                lx = a[0]; ly = a[1] - 14 * d
            } else continue
            label(canvas, "${i + 1}: ${m.label}", lx, ly)
        }
        drawAxes(canvas, cam)
        val lp = loupeProvider?.invoke()
        if (lp != null) {
            val r = CadRenderer.loupeRect(w, h, lp[0], lp[1])
            val cx = r[0] + r[2] / 2f; val cy = r[1] + r[3] / 2f
            canvas.drawRect(r[0].toFloat(), r[1].toFloat(), (r[0] + r[2]).toFloat(), (r[1] + r[3]).toFloat(), loupeFrame)
            val g = 10 * d
            canvas.drawLine(cx - 3 * g, cy, cx - g, cy, cross); canvas.drawLine(cx + g, cy, cx + 3 * g, cy, cross)
            canvas.drawLine(cx, cy - 3 * g, cx, cy - g, cross); canvas.drawLine(cx, cy + g, cx, cy + 3 * g, cross)
            canvas.drawCircle(cx, cy, 2.5f * d, cross)
            // parmak konumunu da işaretle
            canvas.drawCircle(lp[0], lp[1], 26 * d, loupeFrame)
        }
    }

    private val dxfText = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun drawTexts(c: Canvas, tab: ViewerTab, w: Int, h: Int) {
        val cam = tab.camera
        val wpp = cam.worldPerPixel(cam.focusDist, h)
        var drawn = 0
        for (t in tab.model.texts) {
            val px = t.h / wpp
            if (px < 3.5 || px > 600) continue
            val p = cam.project(doubleArrayOf(t.x, t.y, 0.0), w, h) ?: continue
            if (p[0] < -w || p[0] > 2 * w || p[1] < -h || p[1] > 2 * h) continue
            dxfText.color = if (t.color == Color.BLACK) Color.WHITE else t.color
            dxfText.textSize = px.toFloat()
            c.save()
            c.rotate((-Math.toDegrees(t.rot)).toFloat(), p[0], p[1])
            var yy = p[1]
            for (line in t.s.split('\n')) {
                c.drawText(line, p[0], yy, dxfText)
                yy += (px * 1.35).toFloat()
            }
            c.restore()
            if (++drawn > 4000) break
        }
    }

    private fun label(c: Canvas, s: String, x: Float, y: Float) {
        val tw = text.measureText(s)
        val pad = 5 * d
        val r = RectF(x - tw / 2 - pad, y - text.textSize - pad, x + tw / 2 + pad, y + pad * 0.6f)
        c.drawRoundRect(r, 6 * d, 6 * d, box)
        c.drawRoundRect(r, 6 * d, 6 * d, boxStroke)
        c.drawText(s, x - tw / 2, y - 2 * d, text)
    }

    private fun drawAxes(c: Canvas, cam: Camera) {
        val cx = 40 * d; val cy = height - 40 * d; val len = 26 * d
        val axes = arrayOf(doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, 1.0, 0.0), doubleArrayOf(0.0, 0.0, 1.0))
        val cols = intArrayOf(Color.rgb(235, 80, 80), Color.rgb(90, 200, 90), Color.rgb(90, 140, 255))
        val names = arrayOf("X", "Y", "Z")
        // arkadakiler önce
        val order = (0..2).sortedBy { V.dot(axes[it], cam.back) }
        for (k in order) {
            val sx = V.dot(axes[k], cam.right).toFloat()
            val sy = -V.dot(axes[k], cam.up).toFloat()
            axisPaint.color = cols[k]; axisText.color = cols[k]
            c.drawLine(cx, cy, cx + sx * len, cy + sy * len, axisPaint)
            c.drawText(names[k], cx + sx * (len + 8 * d) - 4 * d, cy + sy * (len + 8 * d) + 4 * d, axisText)
        }
    }
}
