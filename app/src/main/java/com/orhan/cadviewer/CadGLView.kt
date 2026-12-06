package com.orhan.cadviewer

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.GLSurfaceView
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ViewConfiguration
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * OpenGL görünümü + dokunmatik hareketler:
 *  - tek parmak: döndürme
 *  - iki parmak sürükleme: kaydırma (pan)
 *  - iki parmak sıkıştırma: parmakların ortasına doğru zoom
 *  - iki parmak çevirme (isteğe bağlı): ekran düzleminde döndürme
 *  - dokunma / çift dokunma / uzun basma
 */
@SuppressLint("ViewConstructor")
class CadGLView(context: Context, val renderer: CadRenderer) : GLSurfaceView(context) {

    interface Listener {
        fun onGestureStart(x: Float, y: Float)
        fun onOrbit(dx: Float, dy: Float)
        fun onPan(dx: Float, dy: Float)
        fun onZoom(factor: Double, cx: Float, cy: Float)
        fun onRoll(angle: Double)
        fun onGestureEnd()
        fun onTap(x: Float, y: Float)
        fun onDoubleTap(x: Float, y: Float)
        fun onLongPress(x: Float, y: Float)
        fun onLoupe(x: Float, y: Float)
        fun onLoupeEnd(x: Float, y: Float)
    }

    /** true dönerse uzun basma büyüteç açar (ölçüm modu) */
    var loupeEnabled: () -> Boolean = { false }

    var listener: Listener? = null
    var rollEnabled = false

    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var mode = 0 // 0 yok, 1 döndürme, 2 iki parmak, 3 bekle (parmaklar kalkana kadar)
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var lastCx = 0f
    private var lastCy = 0f
    private var lastSpan = 0f
    private var lastAngle = 0.0
    private var started = false

    private val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            listener?.onTap(e.x, e.y); return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            listener?.onDoubleTap(e.x, e.y); return true
        }
        override fun onLongPress(e: MotionEvent) {
            if (mode != 0) return
            if (loupeEnabled()) {
                mode = 4
                started = true
                listener?.onLoupe(e.x, e.y)
            } else listener?.onLongPress(e.x, e.y)
        }
    })

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(CadRenderer.ConfigChooser())
        preserveEGLContextOnPause = true
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (mode != 2 && mode != 3 && mode != 4) detector.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mode = 0
                started = false
                downX = e.x; downY = e.y; lastX = e.x; lastY = e.y
                listener?.onGestureStart(e.x, e.y)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (e.pointerCount >= 2) {
                    // iki parmak başladı: uzun basma / dokunma iptal
                    detector.onTouchEvent(MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL })
                    mode = 2
                    started = true
                    readTwo(e)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (mode == 4) {
                    listener?.onLoupe(e.x, e.y)
                } else if (mode == 0 && e.pointerCount == 1) {
                    if (hypot(e.x - downX, e.y - downY) > slop) {
                        mode = 1
                        started = true
                        lastX = e.x; lastY = e.y
                    }
                } else if (mode == 1 && e.pointerCount == 1) {
                    val dx = e.x - lastX; val dy = e.y - lastY
                    lastX = e.x; lastY = e.y
                    if (dx != 0f || dy != 0f) listener?.onOrbit(dx, dy)
                } else if (mode == 2 && e.pointerCount >= 2) {
                    val cx = (e.getX(0) + e.getX(1)) / 2
                    val cy = (e.getY(0) + e.getY(1)) / 2
                    val span = hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))
                    val ang = atan2((e.getY(1) - e.getY(0)).toDouble(), (e.getX(1) - e.getX(0)).toDouble())
                    val dx = cx - lastCx; val dy = cy - lastCy
                    if (dx != 0f || dy != 0f) listener?.onPan(dx, dy)
                    if (lastSpan > 10f && span > 10f) {
                        val f = (span / lastSpan).toDouble()
                        if (f != 1.0) listener?.onZoom(f, cx, cy)
                    }
                    if (rollEnabled) {
                        var da = ang - lastAngle
                        if (da > Math.PI) da -= 2 * Math.PI
                        if (da < -Math.PI) da += 2 * Math.PI
                        if (da != 0.0) listener?.onRoll(da)
                    }
                    lastCx = cx; lastCy = cy; lastSpan = span; lastAngle = ang
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // bir parmak kalktı: kalan parmakla istem dışı dönmeyi önle
                if (mode == 2) mode = 3
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (mode == 4) {
                    if (e.actionMasked == MotionEvent.ACTION_UP) listener?.onLoupeEnd(e.x, e.y) else listener?.onLoupeEnd(-1f, -1f)
                    mode = 0
                    started = false
                    return true
                }
                if (started) listener?.onGestureEnd()
                mode = 0
                started = false
            }
        }
        return true
    }

    private fun readTwo(e: MotionEvent) {
        lastCx = (e.getX(0) + e.getX(1)) / 2
        lastCy = (e.getY(0) + e.getY(1)) / 2
        lastSpan = hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))
        lastAngle = atan2((e.getY(1) - e.getY(0)).toDouble(), (e.getX(1) - e.getX(0)).toDouble())
    }
}
