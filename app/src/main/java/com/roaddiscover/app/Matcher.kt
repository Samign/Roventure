package com.roaddiscover.app

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max

/** Snaps a GPS track onto known road segments. Pure logic, no Android dependencies. */
object Matcher {
    const val HEADING_TOLERANCE_DEG = 35.0

    /** span = [lat1, lon1, lat2, lon2, heading, tolerance metres]. Newly driven segments are marked and added to out. */
    fun matchSpan(cells: Map<Long, List<Segment>>, span: DoubleArray, out: MutableList<Segment>) {
        val lat1 = span[0]; val lon1 = span[1]; val lat2 = span[2]; val lon2 = span[3]
        val heading = span[4]; val tol = span[5]
        val d = Geo.distance(lat1, lon1, lat2, lon2)
        val steps = max(1, ceil(d / 6.0).toInt())
        for (i in 0..steps) {
            val t = i.toDouble() / steps
            matchPoint(cells, lat1 + (lat2 - lat1) * t, lon1 + (lon2 - lon1) * t, heading, tol, out)
        }
    }

    fun matchPoint(
        cells: Map<Long, List<Segment>>,
        lat: Double, lon: Double, heading: Double, tol: Double,
        out: MutableList<Segment>,
    ) {
        // Segments are <= 30 m, so anything whose midpoint is further than tol + 15 m can't match.
        val reach = tol + RoadDatabase.MAX_SEGMENT_M / 2
        val dLat = reach / Geo.M_PER_DEG_LAT
        val dLon = reach / (Geo.M_PER_DEG_LAT * cos(Math.toRadians(lat)))
        val x = Cells.cx(lon)
        val y = Cells.cy(lat)
        for (cy in y - 1..y + 1) for (cx in x - 1..x + 1) {
            val list = cells[Cells.key(cx, cy)] ?: continue
            for (s in list) {
                if (s.driven) continue
                if (abs(s.midLat - lat) > dLat || abs(s.midLon - lon) > dLon) continue
                if (Geo.pointToSegment(lat, lon, s.lat1, s.lon1, s.lat2, s.lon2) > tol) continue
                // Ignore cross streets at junctions: direction of travel must follow the road.
                if (s.length >= 4.0 && Geo.axisDiff(heading, s.bearing) > HEADING_TOLERANCE_DEG) continue
                s.driven = true
                out.add(s)
            }
        }
    }
}
