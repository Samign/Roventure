package com.roaddiscover.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Semicircle lean-angle gauge with this-ride and all-time markers. Redraws itself ~30×/s while shown. */
class LeanGaugeView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private val maxDeg = 60f
    private val d = resources.displayMetrics.density
    private val accent = 0xFFFF7A1A.toInt()
    private val danger = 0xFFFF3B30.toInt()

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = 0xD9121418.toInt()
    }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = 0x40FFFFFF; strokeWidth = 10 * d; strokeCap = Paint.Cap.BUTT
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 10 * d; strokeCap = Paint.Cap.BUTT
    }
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x99FFFFFF.toInt(); strokeWidth = 1.5f * d }
    private val rideMark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent; strokeWidth = 3 * d }
    private val bestMark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; strokeWidth = 3 * d }
    private val bike = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; strokeWidth = 4 * d; strokeCap = Paint.Cap.ROUND; style = Paint.Style.STROKE
    }
    private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 30 * d; textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD)
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xB3FFFFFF.toInt(); textSize = 11 * d; textAlign = Paint.Align.CENTER
    }
    private val arc = RectF()
    private val panel = RectF()

    private val ticker = object : Runnable {
        override fun run() {
            invalidate()
            postDelayed(this, 33)
        }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); post(ticker) }
    override fun onDetachedFromWindow() { removeCallbacks(ticker); super.onDetachedFromWindow() }
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        removeCallbacks(ticker)
        if (visibility == VISIBLE && isAttachedToWindow) post(ticker)
    }

    /** Gauge angle: 0 = straight up, + = right. Returns screen angle in degrees for Canvas arcs. */
    private fun screenAngle(lean: Float) = -90f + (lean / maxDeg) * 90f

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        panel.set(0f, 0f, w, h)
        c.drawRoundRect(panel, 14 * d, 14 * d, bg)

        val cx = w / 2
        val r = minOf(w / 2 - 14 * d, h - 40 * d)
        val cy = 12 * d + r
        arc.set(cx - r, cy - r, cx + r, cy + r)

        // track
        c.drawArc(arc, 180f, 180f, false, track)

        if (!LeanSensor.calibrated) {
            small.textSize = 13 * d
            c.drawText("Tap to calibrate", cx, cy - r / 3, small)
            small.textSize = 11 * d
            c.drawText("Bike upright, phone mounted", cx, cy - r / 3 + 16 * d, small)
            return
        }

        val lean = RideStats.leanDeg.toFloat().coerceIn(-maxDeg, maxDeg)
        fill.color = if (abs(lean) >= 45f) danger else accent
        val a0 = -90f
        val a1 = screenAngle(lean)
        c.drawArc(arc, minOf(a0, a1), abs(a1 - a0), false, fill)

        // ticks every 15°
        var t = -60
        while (t <= 60) {
            val ang = Math.toRadians(screenAngle(t.toFloat()).toDouble())
            val inner = r - 10 * d
            val outer = r + if (t == 0) 9 * d else 6 * d
            c.drawLine(
                cx + (cos(ang) * inner).toFloat(), cy + (sin(ang) * inner).toFloat(),
                cx + (cos(ang) * outer).toFloat(), cy + (sin(ang) * outer).toFloat(), tick
            )
            t += 15
        }

        /** Marker at a signed lean (+ right, - left). */
        fun marker(lean: Double, p: Paint) {
            if (abs(lean) <= 0.5) return
            val ang = Math.toRadians(screenAngle(lean.toFloat().coerceIn(-maxDeg, maxDeg)).toDouble())
            val inner = r - 13 * d
            val outer = r + 5 * d
            c.drawLine(
                cx + (cos(ang) * inner).toFloat(), cy + (sin(ang) * inner).toFloat(),
                cx + (cos(ang) * outer).toFloat(), cy + (sin(ang) * outer).toFloat(), p
            )
        }
        // white = all-time best, orange = this ride
        marker(RideStats.bestRight(), bestMark)
        marker(-RideStats.bestLeft(), bestMark)
        marker(RideStats.rideMaxRight, rideMark)
        marker(-RideStats.rideMaxLeft, rideMark)

        // little leaning bike: wheel line + rider dot
        val bikeLen = r * 0.42f
        val la = Math.toRadians(lean.toDouble())
        val bx = cx + (sin(la) * bikeLen).toFloat()
        val by = cy - 6 * d - (cos(la) * bikeLen).toFloat()
        c.drawLine(cx, cy - 6 * d, bx, by, bike)
        c.drawCircle(bx, by, 4 * d, bike)

        // numbers
        val side = when { lean > 0.5f -> "R "; lean < -0.5f -> "L "; else -> "" }
        c.drawText("$side${abs(lean).toInt()}°", cx, cy - r * 0.55f, big)
        c.drawText(
            "MAX  L ${RideStats.rideMaxLeft.toInt()}°  ·  R ${RideStats.rideMaxRight.toInt()}°",
            cx, h - 10 * d, small
        )
    }
}
