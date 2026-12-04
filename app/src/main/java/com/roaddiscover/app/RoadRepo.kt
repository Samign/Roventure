package com.roaddiscover.app

import android.content.Context
import android.location.Location
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max

/**
 * Shared state for the app and the tracking service.
 * Everything public must be called on the main thread; disk and network work runs on background threads.
 */
object RoadRepo {
    private const val MAX_CELLS_IN_MEMORY = 500
    private const val MAX_FETCH_QUEUE = 40
    private const val MAX_ACCURACY_M = 35f

    private lateinit var db: RoadDatabase
    private val io = Executors.newSingleThreadExecutor()
    private val net = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** In-memory road segments by cell. */
    val cells = HashMap<Long, List<Segment>>()
    private val loading = HashSet<Long>()
    private val fetched = HashSet<Long>()
    private var fetchedLoaded = false
    private val fetchQueue = ArrayDeque<Long>()
    private var fetchingCell: Long? = null
    private val retryAfter = HashMap<Long, Long>()
    private val rematchCells = HashSet<Long>()
    private val drivenIds = HashSet<Long>()

    /** Recent GPS track spans [lat1, lon1, lat2, lon2, heading, tolerance], re-matched once road data arrives. */
    private val recentTrack = ArrayDeque<DoubleArray>()
    private var prevFix: Location? = null

    var tracking = false
        private set
    var drivenMeters = 0.0
        private set
    var sessionNewMeters = 0.0
        private set
    var lastError: String? = null
        private set

    private val listeners = ArrayList<() -> Unit>()
    var onNewRoad: ((Double) -> Unit)? = null

    private var initialized = false
    private var notifyPosted = false
    private val notifyRunnable = Runnable {
        notifyPosted = false
        listeners.toList().forEach { it() }
    }

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        db = RoadDatabase(context.applicationContext)
        io.execute {
            val f = db.fetchedCells()
            val m = db.drivenMeters()
            main.post {
                fetched.addAll(f)
                fetchedLoaded = true
                drivenMeters = m
                pumpFetch()
                notifyChanged()
            }
        }
    }

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    private fun notifyChanged() {
        if (!notifyPosted) {
            notifyPosted = true
            main.post(notifyRunnable)
        }
    }

    fun setTracking(on: Boolean) {
        tracking = on
        if (on) sessionNewMeters = 0.0
        prevFix = null
        notifyChanged()
    }

    val pendingFetches: Int get() = fetchQueue.size + if (fetchingCell != null) 1 else 0

    // ---------------------------------------------------------------- loading

    /** Make sure these cells are in memory, and optionally download any we have never fetched. */
    fun ensureCells(keys: List<Long>, fetchMissing: Boolean, priority: Boolean, centerLat: Double, centerLon: Double) {
        for (key in keys) {
            if (!cells.containsKey(key) && key !in loading) loadCell(key)
        }
        if (fetchMissing) {
            val toAdd = keys.filter { it !in fetched && it != fetchingCell }
            if (priority) {
                // Closest first, and ahead of anything the user merely scrolled past.
                for (key in toAdd.asReversed()) { fetchQueue.remove(key); fetchQueue.addFirst(key) }
            } else {
                for (key in toAdd) if (key !in fetchQueue) fetchQueue.addLast(key)
            }
            while (fetchQueue.size > MAX_FETCH_QUEUE) fetchQueue.removeLast()
            pumpFetch()
        }
        evict(keys, centerLat, centerLon)
    }

    private fun evict(keep: List<Long>, lat: Double, lon: Double) {
        if (cells.size <= MAX_CELLS_IN_MEMORY) return
        val keepSet = keep.toHashSet()
        val cx = Cells.cx(lon)
        val cy = Cells.cy(lat)
        val victims = cells.keys.filter { it !in keepSet }
            .sortedByDescending { max(abs(Cells.cxOf(it) - cx), abs(Cells.cyOf(it) - cy)) }
            .take(cells.size - MAX_CELLS_IN_MEMORY + 50)
        victims.forEach { cells.remove(it) }
    }

    private fun loadCell(key: Long) {
        loading.add(key)
        io.execute {
            val list = db.loadCell(key)
            main.post {
                loading.remove(key)
                for (s in list) if (s.id in drivenIds) s.driven = true
                cells[key] = list
                if (rematchCells.remove(key)) rematchTrack()
                notifyChanged()
            }
        }
    }

    private fun pumpFetch() {
        if (!fetchedLoaded || fetchingCell != null) return
        val now = SystemClock.elapsedRealtime()
        var key: Long? = null
        val it = fetchQueue.iterator()
        while (it.hasNext()) {
            val k = it.next()
            if (k in fetched) { it.remove(); continue }
            if ((retryAfter[k] ?: 0L) > now) continue
            it.remove(); key = k; break
        }
        if (key == null) {
            if (fetchQueue.isNotEmpty()) main.postDelayed({ pumpFetch() }, 5_000)
            notifyChanged()
            return
        }
        val cell: Long = key
        fetchingCell = cell
        notifyChanged()
        val b = Cells.bounds(cell)
        net.execute {
            try {
                val ways = Overpass.fetch(b[0], b[1], b[2], b[3])
                io.execute {
                    val touched = db.insertCell(cell, ways)
                    main.post { onFetched(cell, touched) }
                }
            } catch (e: Exception) {
                main.post {
                    fetchingCell = null
                    lastError = "Couldn't download roads (${e.message ?: "network error"}). Retrying…"
                    retryAfter[cell] = SystemClock.elapsedRealtime() + 20_000
                    fetchQueue.addLast(cell)
                    main.postDelayed({ pumpFetch() }, 3_000)
                    notifyChanged()
                }
            }
        }
    }

    private fun onFetched(cell: Long, touched: Set<Long>) {
        fetchingCell = null
        lastError = null
        fetched.add(cell)
        retryAfter.remove(cell)
        // Reload every cell that received new segments; re-match the recent track there.
        for (k in touched + cell) {
            if (cells.containsKey(k) || k == cell) {
                cells.remove(k)
                rematchCells.add(k)
                if (k !in loading) loadCell(k)
            }
        }
        // Throttle a little to be polite to the free Overpass servers.
        main.postDelayed({ pumpFetch() }, 400)
        notifyChanged()
    }

    fun requestViewport(s: Double, w: Double, n: Double, e: Double, zoom: Double) {
        val keys = Cells.inBox(s, w, n, e, 400) ?: return
        val fetch = zoom >= 13.0 && keys.size <= 40
        ensureCells(keys, fetch, priority = false, centerLat = (s + n) / 2, centerLon = (w + e) / 2)
    }

    // ---------------------------------------------------------------- GPS matching

    fun onLocation(loc: Location) {
        ensureCells(Cells.around(loc.latitude, loc.longitude, 1), fetchMissing = true, priority = true,
            centerLat = loc.latitude, centerLon = loc.longitude)

        if (loc.hasAccuracy() && loc.accuracy > MAX_ACCURACY_M) return
        val prev = prevFix
        if (prev == null) { prevFix = loc; return }

        val d = Geo.distance(prev.latitude, prev.longitude, loc.latitude, loc.longitude)
        if (d < 3.0) return // standing still; keep the older anchor so slow movement adds up
        prevFix = loc
        val dt = (loc.elapsedRealtimeNanos - prev.elapsedRealtimeNanos) / 1e9
        if (d > 400 || dt > 60 || dt <= 0) return // GPS gap or jump: don't draw a line across it

        val heading = Geo.bearing(prev.latitude, prev.longitude, loc.latitude, loc.longitude)
        val acc = if (loc.hasAccuracy()) loc.accuracy.toDouble() else 15.0
        val tol = (acc * 0.8).coerceIn(10.0, 20.0)
        val span = doubleArrayOf(prev.latitude, prev.longitude, loc.latitude, loc.longitude, heading, tol)
        recentTrack.addLast(span)
        while (recentTrack.size > 900) recentTrack.removeFirst() // ~15 minutes at 1 Hz

        val newly = ArrayList<Segment>()
        matchSpan(span, newly)
        commit(newly)
    }

    private fun rematchTrack() {
        if (recentTrack.isEmpty()) return
        val newly = ArrayList<Segment>()
        for (span in recentTrack) matchSpan(span, newly)
        commit(newly)
    }

    private fun matchSpan(span: DoubleArray, out: MutableList<Segment>) = Matcher.matchSpan(cells, span, out)

    private fun commit(newly: List<Segment>) {
        if (newly.isEmpty()) return
        var meters = 0.0
        val ids = ArrayList<Long>(newly.size)
        for (s in newly) { meters += s.length; ids.add(s.id); drivenIds.add(s.id) }
        drivenMeters += meters
        sessionNewMeters += meters
        val now = System.currentTimeMillis()
        io.execute { db.markDriven(ids, now) }
        onNewRoad?.invoke(meters)
        notifyChanged()
    }

    // ---------------------------------------------------------------- stats & maintenance

    /** Returns [total metres, driven metres] of known road inside the box. */
    fun statsIn(s: Double, w: Double, n: Double, e: Double): DoubleArray {
        var total = 0.0
        var driven = 0.0
        for ((key, list) in cells) {
            val b = Cells.bounds(key)
            if (b[2] < s || b[0] > n || b[3] < w || b[1] > e) continue
            for (seg in list) {
                if (seg.midLat < s || seg.midLat > n || seg.midLon < w || seg.midLon > e) continue
                total += seg.length
                if (seg.driven) driven += seg.length
            }
        }
        return doubleArrayOf(total, driven)
    }

    fun hasRoadsFor(keys: List<Long>) = keys.any { it in fetched }

    fun resetProgress() {
        drivenIds.clear()
        for (list in cells.values) for (s in list) s.driven = false
        drivenMeters = 0.0
        sessionNewMeters = 0.0
        recentTrack.clear()
        io.execute { db.resetProgress() }
        notifyChanged()
    }
}
