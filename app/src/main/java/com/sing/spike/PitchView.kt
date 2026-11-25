package com.sing.spike

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import kotlin.math.log2

/**
 * 实时音高曲线（自绘 Canvas，经典 View——T0 刻意不引 Compose/AndroidX）。
 * 纵轴对数刻度 55-1250Hz，横轴最近 8 秒；未检出段断线；目标音画参考线。
 * add() 可在任意线程调用（内部同步 + postInvalidateOnAnimation）。
 */
class PitchView(context: Context, attrs: AttributeSet?) : View(context, attrs) {

    private class Pt(val tMs: Long, val f0: Double?)

    private val pts = ArrayList<Pt>(512)
    private val lock = Any()
    private val spanMs = 8000L
    private val minF = 55.0
    private val maxF = 1250.0

    var targetF0: Double? = null

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2A3540")
        strokeWidth = 1f
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#5A6B7A")
        textSize = 22f
    }
    private val curvePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#4DD0E1")
        strokeWidth = 5f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val targetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#7CFC9B")
        strokeWidth = 2f
    }

    fun add(tMs: Long, f0: Double?) {
        synchronized(lock) {
            pts.add(Pt(tMs, f0))
            while (pts.isNotEmpty() && tMs - pts.first().tMs > spanMs + 1000) {
                pts.removeAt(0)
            }
        }
        postInvalidateOnAnimation()
    }

    fun clear() {
        synchronized(lock) { pts.clear() }
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        canvas.drawColor(Color.parseColor("#10151B"))

        // C1..C7 网格
        var m = 24
        while (m <= 96) {
            val y = yFor(Notes.freqFromMidi(m), h)
            canvas.drawLine(0f, y, w, y, gridPaint)
            canvas.drawText(Notes.name(m), 10f, y - 8f, labelPaint)
            m += 12
        }
        targetF0?.let {
            val y = yFor(it, h)
            canvas.drawLine(0f, y, w, y, targetPaint)
        }

        val now = System.currentTimeMillis()
        val path = Path()
        var pen = false
        var prevT = 0L
        synchronized(lock) {
            for (p in pts) {
                if (p.tMs < now - spanMs) continue
                val x = w * (1.0 - (now - p.tMs).toDouble() / spanMs).toFloat()
                val f0 = p.f0
                if (f0 == null) {
                    pen = false
                } else {
                    val y = yFor(f0, h)
                    if (!pen || p.tMs - prevT > 400) {
                        path.moveTo(x, y)
                        pen = true
                    } else {
                        path.lineTo(x, y)
                    }
                    prevT = p.tMs
                }
            }
        }
        canvas.drawPath(path, curvePaint)
    }

    private fun yFor(f: Double, h: Float): Float {
        val lo = log2(minF)
        val hi = log2(maxF)
        val t = ((log2(f) - lo) / (hi - lo)).coerceIn(0.0, 1.0)
        return h * (1.0 - t).toFloat()
    }
}
