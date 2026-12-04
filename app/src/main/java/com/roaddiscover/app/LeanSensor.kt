package com.roaddiscover.app

import android.content.Context
import android.content.SharedPreferences
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper

/**
 * Feeds the phone's accelerometer and gyroscope into [LeanEstimator].
 * Runs while Motorcycle mode is on and either the app is visible or a ride is being tracked.
 */
object LeanSensor : SensorEventListener {
    val estimator = LeanEstimator()

    private lateinit var sm: SensorManager
    private lateinit var prefs: SharedPreferences
    private var accel: Sensor? = null
    private var gyro: Sensor? = null
    private var registered = false
    private var initialized = false
    private val main = Handler(Looper.getMainLooper())

    var activityVisible = false
        set(v) { field = v; refresh() }

    val hasGyro: Boolean get() = gyro != null
    val calibrated: Boolean get() = estimator.calibrated

    private var lastAccelNs = 0L
    private var lastGyroNs = 0L

    // calibration
    private var calibrating = false
    private val accSum = DoubleArray(3)
    private val gyrSum = DoubleArray(3)
    private val gyrSq = DoubleArray(3)
    private var accN = 0
    private var gyrN = 0

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        sm = context.applicationContext.getSystemService(SensorManager::class.java)
        accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        gyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        prefs = context.applicationContext.getSharedPreferences("lean_cal", Context.MODE_PRIVATE)
        if (prefs.contains("u0")) {
            fun vec(k: String) = DoubleArray(3) { prefs.getFloat("$k$it", 0f).toDouble() }
            estimator.restore(vec("u"), vec("r"), vec("b"))
        }
    }

    /** Start or stop listening depending on current state. */
    fun refresh() {
        if (!initialized) return
        val want = calibrating || (RideStats.motoMode && (activityVisible || RoadRepo.tracking))
        if (want && !registered) {
            lastAccelNs = 0L; lastGyroNs = 0L
            accel?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
            gyro?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
            registered = true
        } else if (!want && registered) {
            sm.unregisterListener(this)
            registered = false
        }
    }

    /**
     * Records "upright" over 2 seconds. [rightHint] is the rider's-right axis in phone
     * coordinates, derived from how the screen is rotated. Calls back true on success,
     * false if the phone was moving too much.
     */
    fun calibrate(rightHint: DoubleArray, done: (Boolean) -> Unit) {
        if (accel == null) { done(false); return }
        accSum.fill(0.0); gyrSum.fill(0.0); gyrSq.fill(0.0); accN = 0; gyrN = 0
        calibrating = true
        refresh()
        main.postDelayed({
            calibrating = false
            val ok = accN > 20 && (gyro == null || gyrN > 20) && gyroVariance() < 0.01
            if (ok) {
                val up = DoubleArray(3) { accSum[it] / accN }
                val bias = if (gyrN > 0) DoubleArray(3) { gyrSum[it] / gyrN } else DoubleArray(3)
                estimator.calibrate(up, rightHint, bias)
                save()
            }
            refresh()
            done(ok)
        }, 2000)
    }

    private fun gyroVariance(): Double {
        if (gyrN == 0) return 0.0
        var v = 0.0
        for (i in 0..2) { val m = gyrSum[i] / gyrN; v += gyrSq[i] / gyrN - m * m }
        return v
    }

    fun invertDirection() {
        estimator.invert()
        save()
    }

    private fun save() {
        val e = prefs.edit()
        for (i in 0..2) {
            e.putFloat("u$i", estimator.up0[i].toFloat())
            e.putFloat("r$i", estimator.right[i].toFloat())
            e.putFloat("b$i", estimator.gyroBias[i].toFloat())
        }
        e.apply()
    }

    override fun onSensorChanged(event: SensorEvent) {
        val v = doubleArrayOf(event.values[0].toDouble(), event.values[1].toDouble(), event.values[2].toDouble())
        when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                val dt = dt(lastAccelNs, event.timestamp); lastAccelNs = event.timestamp
                if (calibrating) { for (i in 0..2) accSum[i] += v[i]; accN++ }
                estimator.onAccelerometer(v, dt)
                if (gyro == null && estimator.calibrated && !calibrating) {
                    estimator.onGpsOnly(RideStats.physicsSpeed, RideStats.gpsYawRate, dt)
                    RideStats.onLean(Math.toDegrees(estimator.lean), true)
                }
            }
            Sensor.TYPE_GYROSCOPE -> {
                val dt = dt(lastGyroNs, event.timestamp); lastGyroNs = event.timestamp
                if (calibrating) {
                    for (i in 0..2) { gyrSum[i] += v[i]; gyrSq[i] += v[i] * v[i] }
                    gyrN++
                    return
                }
                if (!estimator.calibrated) return
                estimator.onGyroscope(v, dt, RideStats.physicsSpeed)
                RideStats.onLean(Math.toDegrees(estimator.lean), true)
            }
        }
    }

    private fun dt(prev: Long, now: Long): Double =
        if (prev == 0L) 0.0 else ((now - prev) / 1e9).coerceIn(0.0, 0.1)

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
