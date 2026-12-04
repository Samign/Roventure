package com.roaddiscover.app

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay

/** Draws every known road: grey if undiscovered, glowing white once driven. */
class RoadOverlay(private val density: Float) : Overlay() {

    private class LineBuf {
        var a = FloatArray(4096)
        var n = 0
        fun add(x1: Float, y1: Float, x2: Float, y2: Float) {
            if (n + 4 > a.size) a = a.copyOf(a.size * 2)
            a[n++] = x1; a[n++] = y1; a[n++] = x2; a[n++] = y2
        }
    }

    private val classWidth = floatArrayOf(1.7f, 1.4f, 1.15f, 1.0f)
    private val grey = Array(4) { LineBuf() }
    private val white = Array(4) { LineBuf() }

    private fun stroke(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val greyPaint = stroke(0xFF4F555E.toInt())
    private val glowPaint = stroke(0x40FFFFFF)
    private val whitePaint = stroke(0xFFFFFFFF.toInt())

    private val gp = GeoPoint(0.0, 0.0)
    private val p1 = Point()
    private val p2 = Point()

    override fun draw(canvas: Canvas, mapView: MapView, shadow: Boolean) {
        if (shadow) return
        val pj = mapView.projection
        val bb = pj.boundingBox
        val zoom = mapView.zoomLevelDouble
        val drawGrey = zoom >= 12.0

        // Pad the box a little so lines entering from off-screen are drawn.
        val padLat = (bb.latNorth - bb.latSouth) * 0.05
        val padLon = (bb.lonEast - bb.lonWest) * 0.05
        val s = bb.latSouth - padLat
        val n = bb.latNorth + padLat
        val w = bb.lonWest - padLon
        val e = bb.lonEast + padLon

        for (b in grey) b.n = 0
        for (b in white) b.n = 0

        for ((key, list) in RoadRepo.cells) {
            val cb = Cells.bounds(key)
            if (cb[2] < s || cb[0] > n || cb[3] < w || cb[1] > e) continue
            for (seg in list) {
                if (!seg.driven && !drawGrey) continue
                if (seg.midLat < s || seg.midLat > n || seg.midLon < w || seg.midLon > e) continue
                gp.setCoords(seg.lat1, seg.lon1)
                pj.toPixels(gp, p1)
                gp.setCoords(seg.lat2, seg.lon2)
                pj.toPixels(gp, p2)
                val buf = if (seg.driven) white[seg.cls] else grey[seg.cls]
                buf.add(p1.x.toFloat(), p1.y.toFloat(), p2.x.toFloat(), p2.y.toFloat())
            }
        }

        // Road width grows with zoom, like a game map.
        val base = density * (1.0f + ((zoom - 12.0).coerceAtLeast(0.0) * 1.1).toFloat())

        for (c in 0..3) {
            val b = grey[c]
            if (b.n == 0) continue
            greyPaint.strokeWidth = base * classWidth[c]
            canvas.drawLines(b.a, 0, b.n, greyPaint)
        }
        for (c in 0..3) {
            val b = white[c]
            if (b.n == 0) continue
            glowPaint.strokeWidth = base * classWidth[c] * 2.6f
            canvas.drawLines(b.a, 0, b.n, glowPaint)
        }
        for (c in 0..3) {
            val b = white[c]
            if (b.n == 0) continue
            whitePaint.strokeWidth = base * classWidth[c] * 1.1f
            canvas.drawLines(b.a, 0, b.n, whitePaint)
        }
    }
}
