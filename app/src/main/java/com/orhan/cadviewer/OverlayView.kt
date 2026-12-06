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
