package com.example.myapplication.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View

/** Menggambar hingga tiga kurva bentuk (50 titik, dinormalisasi 0..1) dalam satu bidang, dengan legenda, untuk membandingkan bentuk detak/denyut. */
class TemplateView @JvmOverloads constructor(c: Context, a: AttributeSet? = null, d: Int = 0) : View(c, a, d) {
    class Curve(val label: String, val y: DoubleArray, val color: Int)

    var curves: List<Curve> = emptyList(); set(v) { field = v; invalidate() }
    private val dp = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * dp; strokeJoin = Paint.Join.ROUND }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f * dp; color = Color.parseColor("#9AA7B0") }
    private val grid = Paint().apply { color = Color.parseColor("#26FFFFFF"); strokeWidth = 1f }

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val pad = 8f * dp; val top = 22f * dp
        for (i in 0..3) cv.drawLine(pad, top + (h - top - pad) * i / 3f, w - pad, top + (h - top - pad) * i / 3f, grid)
        var lx = pad
        for (cu in curves) {
            val y = cu.y; if (y.size < 2) continue
            val lo = y.min(); val hi = y.max(); val span = if (hi - lo < 1e-9) 1.0 else hi - lo
            val p = Path()
            for (i in y.indices) {
                val px = pad + (w - 2 * pad) * i / (y.size - 1); val py = (top + (h - top - pad) * (1 - (y[i] - lo) / span)).toFloat()
                if (i == 0) p.moveTo(px, py) else p.lineTo(px, py)
            }
            line.color = cu.color; cv.drawPath(p, line)
            txt.color = cu.color; cv.drawText("— ${cu.label}", lx, 14f * dp, txt); lx += txt.measureText("— ${cu.label}") + 14f * dp
        }
    }
}
