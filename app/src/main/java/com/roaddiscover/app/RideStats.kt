package com.roaddiscover.app

import android.content.Context
import android.content.SharedPreferences
import android.location.Location
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlin.math.abs
import kotlin.math.min

/**
 * Live speed / lean values plus personal records (high scores). Main thread only.
 * Records are kept separately for car and motorcycle.
 */
object RideStats {
    private const val MIN_LEAN_SPEED = 5.5        // m/s (~20 km/h): no records while paddling around
    private const val MAX_PLAUSIBLE_LEAN = 65.0   // degrees
    private const val MAX_PLAUSIBLE_SPEED = 111.0 // m/s (400 km/h)
    private const val LEAN_HOLD_MS = 500L         // a lean must be held this long to count

    private lateinit var prefs: SharedPreferences
    private val main = Handler(Looper.getMainLooper())
    private var initialized = false

    var motoMode = false
        set(v) { field = v; if (initialized) prefs.edit().putBoolean("moto", v).apply() }

    // ---- live values
    var speedMs = 0.0; private set
    private var lastFixAt = 0L
    /** Speed for physics; 0 if GPS has gone quiet. */
    val physicsSpeed: Double get() = if (SystemClock.elapsedRealtime() - lastFixAt < 4000) speedMs else 0.0
    val hasLiveSpeed: Boolean get() = SystemClock.elapsedRealtime() - lastFixAt < 4000

    var leanDeg = 0.0; private set
    var leanValid = false; private set

    // ---- this ride
    var rideTopSpeed = 0.0; private set
    var rideMaxLeft = 0.0; private set
    var rideMaxRight = 0.0; private set

    // ---- all-time records
    class Record(val value: Double, val time: Long)
    fun record(key: String): Record? {
        val v = prefs.getFloat(key, -1f)
        return if (v < 0) null else Record(v.toDouble(), prefs.getLong("${key}_t", 0))
    }
    private val cache = HashMap<String, Double>()
    private fun best(key: String) = cache.getOrPut(key) { prefs.getFloat(key, 0f).toDouble() }

    val speedKey: String get() = if (motoMode) "moto_speed" else "car_speed"
    const val LEFT_KEY = "moto_lean_left"
    const val RIGHT_KEY = "moto_lean_right"
    fun bestSpeed() = best(speedKey)
    fun bestLeft() = best(LEFT_KEY)
    fun bestRight() = best(RIGHT_KEY)

    /** Called with a message like "NEW TOP SPEED 152 km/h". */
    var onRecord: ((String) -> Unit)? = null
    private var lastRecordMsgAt = 0L

    // ---- GPS-derived turn rate (fallback for phones without a gyroscope)
    var gpsYawRate = 0.0; private set
    private var prevBearing = Float.NaN
    private var prevBearingAt = 0L
    private var prevValidSpeed = -1.0
    private var prevValidAt = 0L

    // ---- lean hold window
    private val winT = LongArray(128)
    private val winV = DoubleArray(128)
    private var winN = 0
    private var winHead = 0

    fun init(context: Context) {
        if (initialized) return
        prefs = context.applicationContext.getSharedPreferences("ride_stats", Context.MODE_PRIVATE)
        initialized = true
        motoMode = prefs.getBoolean("moto", false)
    }

    fun startRide() {
        rideTopSpeed = 0.0; rideMaxLeft = 0.0; rideMaxRight = 0.0
        prevValidSpeed = -1.0; prevBearing = Float.NaN; winN = 0
    }

    fun onLocation(loc: Location) {
        val now = SystemClock.elapsedRealtime()
        if (loc.hasSpeed()) {
            speedMs = loc.speed.toDouble()
            lastFixAt = now
        }
        // Turn rate from GPS heading, for the no-gyro fallback.
        if (loc.hasBearing() && loc.hasSpeed() && loc.speed > 3f) {
            if (!prevBearing.isNaN()) {
                val dt = (now - prevBearingAt) / 1000.0
                if (dt in 0.2..3.0) {
                    var d = (loc.bearing - prevBearing).toDouble()
                    while (d > 180) d -= 360
                    while (d < -180) d += 360
                    gpsYawRate = Math.toRadians(d) / dt // + = turning right (clockwise)
                }
            }
            prevBearing = loc.bearing; prevBearingAt = now
        } else {
            gpsYawRate = 0.0; prevBearing = Float.NaN
        }

        if (!RoadRepo.tracking || !loc.hasSpeed()) return
        // Only trust a speed when GPS says it's accurate, and when the previous fix agrees.
        var ok = !loc.hasAccuracy() || loc.accuracy <= 25f
        if (Build.VERSION.SDK_INT >= 26 && loc.hasSpeedAccuracy()) ok = ok && loc.speedAccuracyMetersPerSecond <= 2f
        ok = ok && loc.speed < MAX_PLAUSIBLE_SPEED
        if (!ok) { prevValidSpeed = -1.0; return }
        val s = loc.speed.toDouble()
        val sustained = if (prevValidSpeed >= 0 && now - prevValidAt < 2500) min(s, prevValidSpeed) else 0.0
        prevValidSpeed = s; prevValidAt = now
        if (sustained > rideTopSpeed) rideTopSpeed = sustained
        val key = speedKey
        if (sustained > best(key) + 0.05 && sustained > 3.0) {
            save(key, sustained)
            announce("NEW TOP SPEED  ${Format.speed(sustained)}")
        }
    }

    /** Called ~50×/s by the lean sensor. */
    fun onLean(deg: Double, valid: Boolean) {
        leanDeg = deg
        leanValid = valid
        if (!valid || !motoMode || !RoadRepo.tracking || physicsSpeed < MIN_LEAN_SPEED) { winN = 0; return }
        if (abs(deg) > MAX_PLAUSIBLE_LEAN) { winN = 0; return }
        val now = SystemClock.elapsedRealtime()
        winHead = (winHead + 1) % winT.size
        winT[winHead] = now; winV[winHead] = deg
        if (winN < winT.size) winN++
        // Find the lean that has been held for the whole last LEAN_HOLD_MS.
        var minRight = Double.MAX_VALUE
        var minLeft = Double.MAX_VALUE
        var oldest = now
        var i = winHead
        for (k in 0 until winN) {
            if (now - winT[i] > LEAN_HOLD_MS) break
            oldest = winT[i]
            minRight = min(minRight, winV[i])
            minLeft = min(minLeft, -winV[i])
            i = (i - 1 + winT.size) % winT.size
        }
        if (now - oldest < LEAN_HOLD_MS - 60) return // window not full yet
        if (minRight > rideMaxRight) rideMaxRight = minRight
        if (minLeft > rideMaxLeft) rideMaxLeft = minLeft
        if (minRight > best(RIGHT_KEY) + 0.2 && minRight > 5) {
            save(RIGHT_KEY, minRight); announce("NEW LEAN RECORD  R ${minRight.toInt()}°")
        }
        if (minLeft > best(LEFT_KEY) + 0.2 && minLeft > 5) {
            save(LEFT_KEY, minLeft); announce("NEW LEAN RECORD  L ${minLeft.toInt()}°")
        }
    }

    private fun save(key: String, v: Double) {
        cache[key] = v
        prefs.edit().putFloat(key, v.toFloat()).putLong("${key}_t", System.currentTimeMillis()).apply()
    }

    private fun announce(msg: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastRecordMsgAt < 250) return
        lastRecordMsgAt = now
        onRecord?.invoke(msg)
    }

    fun resetRecords() {
        val e = prefs.edit()
        for (k in listOf("car_speed", "moto_speed", LEFT_KEY, RIGHT_KEY)) { e.remove(k); e.remove("${k}_t") }
        e.apply()
        cache.clear()
        rideTopSpeed = 0.0; rideMaxLeft = 0.0; rideMaxRight = 0.0
    }
}
