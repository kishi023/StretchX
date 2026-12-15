package com.vstretch.app.gyro

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import com.vstretch.app.Ui
import kotlin.math.abs
import kotlin.math.max

/** Biểu đồ X/Y/Z theo thời gian thực (cửa sổ ~5 s). Chỉ vẽ dữ liệu cảm biến thật; không nội suy hay làm mượt. */
class GyroChartView(c: Context) : View(c) {
    class Data(val n: Int, val t: LongArray, val x: FloatArray, val y: FloatArray, val z: FloatArray)

    private val d = c.resources.displayMetrics.density
    private val bgP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.SURFACE_HI }
    private val gridP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.LINE; style = Paint.Style.STROKE; strokeWidth = d }
    private val lineP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.6f * d; strokeJoin = Paint.Join.ROUND
    }
    private val txtP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.DIM; textSize = 10f * d }
    private val path = Path()
    private val rect = RectF()
    private var data: Data? = null
    private var scale = 0.05f

    fun setData(v: Data?) {
        data = v
        invalidate()
    }

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(MeasureSpec.getSize(w), (190 * d).toInt())
    }

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        rect.set(0f, 0f, w, h)
        cv.drawRoundRect(rect, 12f * d, 12f * d, bgP)
        val top = 22f * d
        val bottom = h - 8f * d
        val mid = (top + bottom) / 2f
        val half = (bottom - top) / 2f
        for (k in -2..2) cv.drawLine(0f, mid + half * k / 2f, w, mid + half * k / 2f, gridP)

        val dd = data
        txtP.textAlign = Paint.Align.CENTER
        if (dd == null || dd.n < 2) {
            cv.drawText("Chưa có dữ liệu — cảm biến chưa chạy", w / 2f, mid - 4f * d, txtP)
            txtP.textAlign = Paint.Align.LEFT
            return
        }
        var peak = 0f
        for (i in 0 until dd.n) peak = max(peak, max(abs(dd.x[i]), max(abs(dd.y[i]), abs(dd.z[i]))))
        val target = max(0.02f, peak * 1.15f)
        scale = if (target > scale) target else max(0.02f, scale * 0.92f + target * 0.08f)

        txtP.textAlign = Paint.Align.LEFT
        cv.drawText(String.format(java.util.Locale.US, "±%.3f rad/s", scale), 8f * d, 14f * d, txtP)

        val tEnd = dd.t[dd.n - 1]
        val win = GyroLab.CHART_WINDOW_NS.toFloat()
        val step = max(1, dd.n / max(1, (w / (2f * d)).toInt()))
        drawSeries(cv, dd, dd.x, Ui.PINK, tEnd, win, step, w, mid, half)
        drawSeries(cv, dd, dd.y, Ui.OK, tEnd, win, step, w, mid, half)
        drawSeries(cv, dd, dd.z, COLOR_Z, tEnd, win, step, w, mid, half)

        // chú giải
        var lx = w - 8f * d
        txtP.textAlign = Paint.Align.RIGHT
        for ((label, col) in listOf("Z" to COLOR_Z, "Y" to Ui.OK, "X" to Ui.PINK)) {
            txtP.color = col
            cv.drawText(label, lx, 14f * d, txtP)
            lx -= 16f * d
        }
        txtP.color = Ui.DIM
        txtP.textAlign = Paint.Align.LEFT
    }

    private fun drawSeries(
        cv: Canvas, dd: Data, v: FloatArray, color: Int, tEnd: Long, win: Float,
        step: Int, w: Float, mid: Float, half: Float
    ) {
        path.rewind()
        lineP.color = color
        var i = 0
        var first = true
        while (true) {
            val idx = if (i < dd.n) i else dd.n - 1
            val x = w - (tEnd - dd.t[idx]).toFloat() / win * w
            val y = mid - v[idx] / scale * half
            if (first) { path.moveTo(x, y); first = false } else path.lineTo(x, y)
            if (idx == dd.n - 1) break
            i += step
        }
        cv.drawPath(path, lineP)
    }

    private companion object {
        const val COLOR_Z = 0xFF60A5FA.toInt()
    }
}
