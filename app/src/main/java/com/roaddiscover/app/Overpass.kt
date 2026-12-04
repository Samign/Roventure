package com.roaddiscover.app

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/** Downloads drivable roads from OpenStreetMap via the Overpass API. */
object Overpass {
    private val endpoints = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.private.coffee/api/interpreter",
        "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
    )

    private const val HIGHWAYS =
        "motorway|trunk|primary|secondary|tertiary|unclassified|residential|living_street|road|" +
            "motorway_link|trunk_link|primary_link|secondary_link|tertiary_link"

    /** Road class used for drawing width: 0 = motorway/trunk ... 3 = residential. */
    fun roadClass(highway: String): Int = when (highway.removeSuffix("_link")) {
        "motorway", "trunk" -> 0
        "primary", "secondary" -> 1
        "tertiary", "unclassified" -> 2
        else -> 3
    }

    @Throws(IOException::class)
    fun fetch(s: Double, w: Double, n: Double, e: Double): List<OsmWay> {
        val bbox = String.format(Locale.US, "%.6f,%.6f,%.6f,%.6f", s, w, n, e)
        val query = "[out:json][timeout:25];" +
            "way[\"highway\"~\"^($HIGHWAYS)$\"][\"area\"!=\"yes\"][\"access\"!~\"^(private|no)$\"]($bbox);" +
            "out geom;"
        var lastError: IOException? = null
        for (endpoint in endpoints) {
            try {
                return parse(post(endpoint, query))
            } catch (ex: IOException) {
                lastError = ex
            } catch (ex: org.json.JSONException) {
                lastError = IOException("Bad response from $endpoint", ex)
            }
        }
        throw lastError ?: IOException("No Overpass endpoint available")
    }

    private fun post(endpoint: String, query: String): String {
        val conn = URL(endpoint).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 40_000
            conn.doOutput = true
            conn.setRequestProperty("User-Agent", "RoadDiscover/1.0 (Android)")
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            conn.outputStream.use { it.write(("data=" + URLEncoder.encode(query, "UTF-8")).toByteArray()) }
            val code = conn.responseCode
            if (code != 200) throw IOException("HTTP $code from $endpoint")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun parse(json: String): List<OsmWay> {
        val elements = JSONObject(json).optJSONArray("elements") ?: return emptyList()
        val out = ArrayList<OsmWay>(elements.length())
        for (i in 0 until elements.length()) {
            val el = elements.optJSONObject(i) ?: continue
            if (el.optString("type") != "way") continue
            val tags = el.optJSONObject("tags") ?: continue
            val geom = el.optJSONArray("geometry") ?: continue
            val lats = ArrayList<Double>(geom.length())
            val lons = ArrayList<Double>(geom.length())
            for (j in 0 until geom.length()) {
                val p = geom.optJSONObject(j) ?: continue // null = node outside query area
                lats.add(p.getDouble("lat"))
                lons.add(p.getDouble("lon"))
            }
            if (lats.size < 2) continue
            out.add(
                OsmWay(
                    id = el.getLong("id"),
                    highway = tags.optString("highway"),
                    name = tags.optString("name").ifEmpty { null },
                    lats = lats.toDoubleArray(),
                    lons = lons.toDoubleArray(),
                )
            )
        }
        return out
    }
}
