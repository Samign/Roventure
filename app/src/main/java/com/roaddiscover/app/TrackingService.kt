package com.roaddiscover.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock

/** Foreground service that keeps GPS running (screen off, other apps open) while you drive. */
class TrackingService : Service() {

    companion object {
        const val ACTION_STOP = "com.roaddiscover.app.STOP"
        private const val CHANNEL = "tracking"
        private const val NOTIFICATION_ID = 1
    }

    private lateinit var locationManager: LocationManager
    private var started = false
    private var lastNotify = 0L

    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            RideStats.onLocation(location)
            RoadRepo.onLocation(location)
        }
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    private val repoListener: () -> Unit = {
        val now = SystemClock.elapsedRealtime()
        if (now - lastNotify > 5_000) {
            lastNotify = now
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
        }
    }

    override fun onCreate() {
        super.onCreate()
        RoadRepo.init(this)
        RideStats.init(this)
        LeanSensor.init(this)
        locationManager = getSystemService(LocationManager::class.java)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Road tracking", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(NOTIFICATION_ID, buildNotification())
        }
        if (!started) {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                stopSelf()
                return START_NOT_STICKY
            }
            started = true
            try {
                locationManager.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER, 1000L, 0f, locationListener, Looper.getMainLooper()
                )
            } catch (e: SecurityException) {
                stopSelf()
                return START_NOT_STICKY
            }
            RideStats.startRide()
            RoadRepo.setTracking(true)
            RoadRepo.addListener(repoListener)
            LeanSensor.refresh() // keeps measuring lean with the screen off in motorcycle mode
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (started) {
            locationManager.removeUpdates(locationListener)
            RoadRepo.removeListener(repoListener)
            RoadRepo.setTracking(false)
            LeanSensor.refresh()
        }
        super.onDestroy()
    }

    private fun notificationText(): String {
        val sb = StringBuilder("New road: ${Format.km(RoadRepo.sessionNewMeters)}")
        if (RideStats.rideTopSpeed > 0) sb.append(" · top ${Format.speed(RideStats.rideTopSpeed)}")
        if (RideStats.motoMode && (RideStats.rideMaxLeft > 0 || RideStats.rideMaxRight > 0)) {
            sb.append(" · lean L ${RideStats.rideMaxLeft.toInt()}° R ${RideStats.rideMaxRight.toInt()}°")
        }
        return sb.toString()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, TrackingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_road)
            .setContentTitle("Exploring roads")
            .setContentText(notificationText())
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_stop), "Stop", stop).build())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return builder.build()
    }
}

object Format {
    fun km(m: Double): String = when {
        m < 1000 -> "${m.toInt()} m"
        m < 100_000 -> String.format(java.util.Locale.US, "%.1f km", m / 1000)
        else -> "${(m / 1000).toInt()} km"
    }

    fun speed(ms: Double): String = "${Math.round(ms * 3.6)} km/h"
}
