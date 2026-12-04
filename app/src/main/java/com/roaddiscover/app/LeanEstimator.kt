package com.roaddiscover.app

import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Estimates motorcycle lean angle from a phone mounted anywhere on the bike (handlebar, tank...).
 *
 * Why not just use the accelerometer? In a steady turn the bike is in balance, so the
 * accelerometer's "down" points along the bike's own vertical and reads ~0° lean.
 * Instead we:
 *  - integrate the gyroscope roll rate for fast, smooth response, and
 *  - slowly correct it towards the physics of a balanced turn: tan(lean) = speed × yawRate / g.
 *  - When (nearly) stopped we correct towards gravity instead, which is then accurate.
 *
 * Pure Kotlin, no Android dependencies, so it can be unit tested. Vectors are in phone
 * sensor coordinates. Lean is in radians, positive = leaning right.
 */
class LeanEstimator {
    companion object {
        const val G = 9.81
        const val MIN_KINEMATIC_SPEED = 4.0 // m/s (~15 km/h)

        fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
        fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(
            a[1] * b[2] - a[2] * b[1],
            a[2] * b[0] - a[0] * b[2],
            a[0] * b[1] - a[1] * b[0],
        )
        fun norm(a: DoubleArray): DoubleArray {
            val l = sqrt(dot(a, a))
            return if (l < 1e-9) a.copyOf() else doubleArrayOf(a[0] / l, a[1] / l, a[2] / l)
        }
    }

    /** "Up" direction in phone coordinates when the bike stands upright. */
    var up0 = doubleArrayOf(0.0, 1.0, 0.0); private set
    /** Rider's right in phone coordinates (perpendicular to up0). */
    var right = doubleArrayOf(1.0, 0.0, 0.0); private set
    /** Direction of travel in phone coordinates. */
    var forward = doubleArrayOf(0.0, 0.0, -1.0); private set
    var gyroBias = DoubleArray(3); private set
    var calibrated = false; private set

    /** Current lean estimate, radians, + = right. */
    var lean = 0.0; private set
    /** Smoothed right-turn yaw rate, rad/s. */
    var yawRate = 0.0; private set

    private var gravityLp: DoubleArray? = null

    /**
     * @param up averaged accelerometer reading with the bike upright and still
     * @param rightHint approximate rider's-right axis in phone coordinates (from screen rotation)
     * @param bias averaged gyroscope reading while still
     */
    fun calibrate(up: DoubleArray, rightHint: DoubleArray, bias: DoubleArray) {
        up0 = norm(up)
        val p = dot(rightHint, up0)
        right = norm(doubleArrayOf(rightHint[0] - p * up0[0], rightHint[1] - p * up0[1], rightHint[2] - p * up0[2]))
        // right-handed (right, forward, up): forward = up × right
        forward = cross(up0, right)
        gyroBias = bias.copyOf()
        lean = 0.0
        yawRate = 0.0
        calibrated = true
    }

    fun restore(up: DoubleArray, right: DoubleArray, bias: DoubleArray) {
        up0 = norm(up)
        this.right = norm(right)
        forward = cross(up0, this.right)
        gyroBias = bias.copyOf()
        calibrated = true
    }

    /** Flip which side counts as right (if the phone was mounted unusually). */
    fun invert() {
        right = doubleArrayOf(-right[0], -right[1], -right[2])
        forward = cross(up0, right)
        lean = -lean
    }

    fun onAccelerometer(a: DoubleArray, dt: Double) {
        val g = gravityLp
        if (g == null) { gravityLp = a.copyOf(); return }
        val k = min(1.0, dt / 0.4) // ~0.4 s low-pass, removes engine vibration
        for (i in 0..2) g[i] += (a[i] - g[i]) * k
    }

    /** Lean according to gravity alone: correct when stopped or riding straight, wrong in turns. */
    fun gravityLean(): Double? {
        val g = gravityLp ?: return null
        return atan2(-dot(g, right), dot(g, up0))
    }

    fun onGyroscope(w: DoubleArray, dt: Double, speed: Double) {
        if (!calibrated || dt <= 0) return
        val wx = w[0] - gyroBias[0]
        val wy = w[1] - gyroBias[1]
        val wz = w[2] - gyroBias[2]
        val wc = doubleArrayOf(wx, wy, wz)

        val rollRate = dot(wc, forward)
        // World vertical seen from the (leaning) phone.
        val c = cos(lean)
        val s = sin(lean)
        val upWorld = doubleArrayOf(c * up0[0] - s * right[0], c * up0[1] - s * right[1], c * up0[2] - s * right[2])
        val yawRight = -dot(wc, upWorld) // clockwise seen from above = turning right
        yawRate += (yawRight - yawRate) * min(1.0, dt / 0.2)

        val predicted = lean + rollRate * dt
        val reference: Double
        val tau: Double
        if (speed >= MIN_KINEMATIC_SPEED) {
            reference = atan(speed * yawRight / G)
            tau = 1.5
        } else {
            reference = gravityLean() ?: predicted
            tau = 0.5
        }
        lean = predicted + (reference - predicted) * min(1.0, dt / tau)
    }

    /** Fallback for phones without a gyroscope: physics estimate from GPS heading changes only. */
    fun onGpsOnly(speed: Double, yawRateRight: Double, dt: Double) {
        val target = if (speed >= MIN_KINEMATIC_SPEED) atan(speed * yawRateRight / G) else (gravityLean() ?: 0.0)
        lean += (target - lean) * min(1.0, dt / 0.8)
    }
}
