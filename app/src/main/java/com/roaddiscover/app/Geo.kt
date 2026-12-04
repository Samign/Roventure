package com.roaddiscover.app

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

object Geo {
    private const val EARTH_R = 6_371_000.0
    const val M_PER_DEG_LAT = 111_320.0

    fun distance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val s1 = sin(dLat / 2)
        val s2 = sin(dLon / 2)
        val a = s1 * s1 + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * s2 * s2
        return 2 * EARTH_R * asin(min(1.0, sqrt(a)))
    }

    /** Initial bearing A -> B in degrees 0..360. */
    fun bearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dl = Math.toRadians(lon2 - lon1)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    /** Distance in metres from point P to segment AB (local flat-earth approximation, fine at < 1 km). */
    fun pointToSegment(
        pLat: Double, pLon: Double,
        aLat: Double, aLon: Double,
        bLat: Double, bLon: Double,
    ): Double {
        val mLon = M_PER_DEG_LAT * cos(Math.toRadians(pLat))
        val ax = (aLon - pLon) * mLon
        val ay = (aLat - pLat) * M_PER_DEG_LAT
        val bx = (bLon - pLon) * mLon
        val by = (bLat - pLat) * M_PER_DEG_LAT
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        var t = if (len2 == 0.0) 0.0 else (-(ax * dx) - (ay * dy)) / len2
        t = t.coerceIn(0.0, 1.0)
        val cx = ax + t * dx
        val cy = ay + t * dy
        return sqrt(cx * cx + cy * cy)
    }

    /** Angle between two undirected lines, 0..90 degrees. */
    fun axisDiff(a: Double, b: Double): Double {
        val d = abs(a - b) % 180.0
        return min(d, 180.0 - d)
    }
}

/**
 * The world is split into a grid of square cells (in degrees). Road data is downloaded,
 * stored and kept in memory per cell.
 */
object Cells {
    const val SIZE = 0.02 // ~2.2 km north-south

    fun cx(lon: Double) = floor(lon / SIZE).toInt()
    fun cy(lat: Double) = floor(lat / SIZE).toInt()
    fun key(cx: Int, cy: Int): Long = (cy.toLong() shl 32) or (cx.toLong() and 0xffffffffL)
    fun keyFor(lat: Double, lon: Double) = key(cx(lon), cy(lat))
    fun cxOf(key: Long) = key.toInt()
    fun cyOf(key: Long) = (key shr 32).toInt()

    /** [south, west, north, east] */
    fun bounds(key: Long): DoubleArray {
        val s = cyOf(key) * SIZE
        val w = cxOf(key) * SIZE
        return doubleArrayOf(s, w, s + SIZE, w + SIZE)
    }

    fun around(lat: Double, lon: Double, radius: Int): List<Long> {
        val x = cx(lon)
        val y = cy(lat)
        val out = ArrayList<Long>((2 * radius + 1) * (2 * radius + 1))
        out.add(key(x, y)) // centre first so it is fetched first
        for (dy in -radius..radius) for (dx in -radius..radius) {
            if (dx != 0 || dy != 0) out.add(key(x + dx, y + dy))
        }
        return out
    }

    fun inBox(s: Double, w: Double, n: Double, e: Double, limit: Int): List<Long>? {
        val x0 = cx(w)
        val x1 = cx(e)
        val y0 = cy(s)
        val y1 = cy(n)
        val count = (x1 - x0 + 1).toLong() * (y1 - y0 + 1)
        if (count > limit || count <= 0) return null
        val out = ArrayList<Long>(count.toInt())
        for (y in y0..y1) for (x in x0..x1) out.add(key(x, y))
        return out
    }
}

/** A short (<= ~30 m) piece of road. */
class Segment(
    val id: Long,
    val cls: Int,
    val lat1: Double, val lon1: Double,
    val lat2: Double, val lon2: Double,
    val length: Double,
    var driven: Boolean,
) {
    val bearing = Geo.bearing(lat1, lon1, lat2, lon2)
    val midLat = (lat1 + lat2) / 2
    val midLon = (lon1 + lon2) / 2
}

class OsmWay(val id: Long, val highway: String, val name: String?, val lats: DoubleArray, val lons: DoubleArray)
