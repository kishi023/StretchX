package com.vstretch.app.audio

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import com.vstretch.app.Ui
import com.vstretch.app.motion.Haptics
import kotlin.math.roundToInt

/**
 * Một băng EQ dạng thanh trượt dọc, gain nguyên -12..+12. Dùng cùng token màu của StretchX 2.9.0.
 * (Thanh trượt dọc chưa có trong bộ thành phần hiện có nên được bổ sung ở đây; MagneticSeekBar là ngang cho tỉ lệ kéo giãn.)
 */
class EqBandView(
    c: Context,
    private val freq: String,
    private val editable: Boolean,
    private val onChange: (Int) -> Unit,
    private val onCommit: () -> Unit
) : View(c) {
    var gain: Int = 0
        set(v) { field = Eq.clamp(v); contentDescription = "Băng $freq Hz, ${Eq.fmt(field)} dB"; invalidate() }

    private val d = c.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val topPad = 22f * d
    private val botPad = 22f * d

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (200 * d).toInt())

    private fun trackTop() = topPad + 6f * d
    private fun trackBot() = height - botPad - 6f * d
    private fun yOf(g: Int): Float = trackTop() + (Eq.MAX - g) / (Eq.MAX - Eq.MIN).toFloat() * (trackBot() - trackTop())

    override fun onDraw(cv: Canvas) {
        val cx = width / 2f
        val a = if (editable) 255 else 110
        p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND
        // rãnh
        p.strokeWidth = 4f * d; p.color = Ui.LINE; p.alpha = a
        cv.drawLine(cx, trackTop(), cx, trackBot(), p)
        // vạch 0 dB
        val y0 = yOf(0)
        p.strokeWidth = 1.5f * d; p.color = Ui.DIM; p.alpha = a
        cv.drawLine(cx - 9f * d, y0, cx + 9f * d, y0, p)
        // phần đã kéo (từ 0 tới giá trị)
        val y = yOf(gain)
        p.strokeWidth = 4f * d; p.color = Ui.PINK; p.alpha = a
        cv.drawLine(cx, y0, cx, y, p)
        // núm
        p.style = Paint.Style.FILL; p.color = Ui.TEXT; p.alpha = a
        cv.drawCircle(cx, y, 9f * d, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 3f * d; p.color = Ui.PINK; p.alpha = a
        cv.drawCircle(cx, y, 9f * d, p)
        // nhãn
        p.style = Paint.Style.FILL; p.textAlign = Paint.Align.CENTER; p.typeface = android.graphics.Typeface.DEFAULT_BOLD
        p.textSize = 11f * d; p.color = if (gain == 0) Ui.MUTED else Ui.TEXT; p.alpha = a
        cv.drawText(Eq.fmt(gain), cx, topPad - 5f * d, p)
        p.typeface = android.graphics.Typeface.DEFAULT; p.textSize = 10f * d; p.color = Ui.DIM; p.alpha = a
        cv.drawText(freq, cx, height - 5f * d, p)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!editable) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> parent?.requestDisallowInterceptTouchEvent(true)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (e.actionMasked == MotionEvent.ACTION_UP) performClick()
                onCommit()
                return true
            }
        }
        if (e.actionMasked == MotionEvent.ACTION_DOWN || e.actionMasked == MotionEvent.ACTION_MOVE) {
            val frac = ((e.y - trackTop()) / (trackBot() - trackTop())).coerceIn(0f, 1f)
            val g = Eq.clamp((Eq.MAX - frac * (Eq.MAX - Eq.MIN)).roundToInt())
            if (g != gain) {
                val crossed = (g == 0) != (gain == 0) && (g == 0 || gain == 0)
                gain = g
                if (crossed) Haptics.tick(this)
                onChange(g)
            }
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }
}

/** Đường cong EQ thu nhỏ (10 điểm) để xem nhanh hình dạng preset. */
class EqCurveView(c: Context, private val gains: IntArray) : View(c) {
    private val d = c.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (56 * d).toInt())

    override fun onDraw(cv: Canvas) {
        val padX = 10f * d; val padY = 8f * d
        val w = width - 2 * padX; val h = height - 2 * padY
        fun x(i: Int) = padX + w * i / (Eq.BANDS - 1)
        fun y(g: Int) = padY + h * (Eq.MAX - g) / (Eq.MAX - Eq.MIN).toFloat()
        p.style = Paint.Style.STROKE; p.strokeWidth = 1f * d; p.color = Ui.LINE
        cv.drawLine(padX, y(0), padX + w, y(0), p)
        val path = Path()
        path.moveTo(x(0), y(gains[0]))
        for (i in 1 until Eq.BANDS) {
            val mx = (x(i - 1) + x(i)) / 2f
            path.cubicTo(mx, y(gains[i - 1]), mx, y(gains[i]), x(i), y(gains[i]))
        }
        p.strokeWidth = 2.5f * d; p.color = Ui.PINK; p.strokeCap = Paint.Cap.ROUND
        cv.drawPath(path, p)
    }
}
