package com.roaddiscover.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapListener
import org.osmdroid.events.ScrollEvent
import org.osmdroid.events.ZoomEvent
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import java.util.Locale

class MainActivity : Activity() {

    companion object {
        private const val REQ_PERMS = 10
        private val DARK_TILES = XYTileSource(
            "CartoDarkNoLabels", 0, 20, 256, ".png",
            arrayOf(
                "https://a.basemaps.cartocdn.com/dark_nolabels/",
                "https://b.basemaps.cartocdn.com/dark_nolabels/",
                "https://c.basemaps.cartocdn.com/dark_nolabels/",
                "https://d.basemaps.cartocdn.com/dark_nolabels/",
            ),
            "© OpenStreetMap contributors © CARTO"
        )
    }

    private lateinit var map: MapView
    private lateinit var pctText: TextView
    private lateinit var viewKmText: TextView
    private lateinit var totalText: TextView
    private lateinit var statusText: TextView
    private lateinit var flashText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var trackBtn: ImageButton
    private var myLocation: MyLocationNewOverlay? = null
    private lateinit var gauge: LeanGaugeView
    private lateinit var speedText: TextView
    private lateinit var topSpeedText: TextView

    private val handler = Handler(Looper.getMainLooper())
    private var startAfterPermission = false
    private var flashMeters = 0.0

    private val viewportRunnable = Runnable { onViewportSettled() }
    private val hudRunnable = Runnable { updateHud() }
    private val flashFade = Runnable {
        flashText.animate().alpha(0f).setDuration(600).withEndAction { flashMeters = 0.0 }.start()
    }

    /** Refreshes the speedometer twice a second while the app is visible. */
    private val liveTicker = object : Runnable {
        override fun run() {
            updateSpeed()
            handler.postDelayed(this, 500)
        }
    }

    private val repoListener: () -> Unit = {
        map.invalidate()
        handler.removeCallbacks(hudRunnable)
        handler.postDelayed(hudRunnable, 250)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        RoadRepo.init(applicationContext)
        RideStats.init(applicationContext)
        LeanSensor.init(applicationContext)
        Configuration.getInstance().load(this, getSharedPreferences("osmdroid", MODE_PRIVATE))
        Configuration.getInstance().userAgentValue = packageName

        setContentView(R.layout.activity_main)
        map = findViewById(R.id.map)
        pctText = findViewById(R.id.pct)
        viewKmText = findViewById(R.id.view_km)
        totalText = findViewById(R.id.total)
        statusText = findViewById(R.id.status)
        flashText = findViewById(R.id.flash)
        progress = findViewById(R.id.progress)
        trackBtn = findViewById(R.id.btn_track)
        gauge = findViewById(R.id.lean_gauge)
        speedText = findViewById(R.id.speed)
        topSpeedText = findViewById(R.id.top_speed)
        gauge.setOnClickListener { if (!LeanSensor.calibrated) calibrateLean() }
        gauge.setOnLongClickListener { calibrateLean(); true }
        applyMode()

        setupMap()

        trackBtn.setOnClickListener { onTrackPressed() }
        findViewById<ImageButton>(R.id.btn_center).setOnClickListener { recenter() }
        findViewById<ImageButton>(R.id.btn_menu).setOnClickListener { showMenu(it) }

        if (hasFineLocation()) enableMyLocation()
        else requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), REQ_PERMS)
    }

    private fun setupMap() {
        map.setTileSource(DARK_TILES)
        map.setMultiTouchControls(true)
        map.zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        map.isTilesScaledToDpi = true
        map.minZoomLevel = 3.0
        map.maxZoomLevel = 19.5
        map.isVerticalMapRepetitionEnabled = false
        val tiles = map.overlayManager.tilesOverlay
        tiles.loadingBackgroundColor = Color.rgb(13, 15, 18)
        tiles.loadingLineColor = Color.rgb(13, 15, 18)
        // Darken the base map so the road overlay pops, like a game map.
        tiles.setColorFilter(ColorMatrixColorFilter(ColorMatrix().apply { setScale(0.7f, 0.72f, 0.78f, 1f) }))

        map.overlays.add(RoadOverlay(resources.displayMetrics.density))

        val prefs = getSharedPreferences("camera", MODE_PRIVATE)
        val lat = prefs.getFloat("lat", 59.3293f).toDouble()
        val lon = prefs.getFloat("lon", 18.0686f).toDouble()
        val zoom = prefs.getFloat("zoom", 12f).toDouble()
        map.controller.setZoom(zoom)
        map.controller.setCenter(GeoPoint(lat, lon))

        map.addMapListener(object : MapListener {
            override fun onScroll(event: ScrollEvent?): Boolean { scheduleViewport(); return false }
            override fun onZoom(event: ZoomEvent?): Boolean { scheduleViewport(); return false }
        })
    }

    private fun enableMyLocation() {
        if (myLocation != null) return
        val overlay = MyLocationNewOverlay(GpsMyLocationProvider(this), map)
        overlay.setPersonIcon(dotBitmap())
        overlay.setDirectionIcon(arrowBitmap())
        overlay.setPersonAnchor(0.5f, 0.5f)
        overlay.setDirectionAnchor(0.5f, 0.5f)
        overlay.enableMyLocation()
        overlay.enableFollowLocation()
        overlay.runOnFirstFix {
            runOnUiThread {
                if (map.zoomLevelDouble < 14) map.controller.setZoom(15.0)
            }
        }
        map.overlays.add(overlay)
        myLocation = overlay
    }

    override fun onResume() {
        super.onResume()
        map.onResume()
        myLocation?.enableMyLocation()
        RoadRepo.addListener(repoListener)
        RoadRepo.onNewRoad = { m -> showFlash(m) }
        RideStats.onRecord = { msg -> showRecord(msg) }
        LeanSensor.activityVisible = true
        handler.post(liveTicker)
        scheduleViewport()
        updateHud()
    }

    override fun onPause() {
        RoadRepo.removeListener(repoListener)
        RoadRepo.onNewRoad = null
        RideStats.onRecord = null
        LeanSensor.activityVisible = false
        handler.removeCallbacks(liveTicker)
        myLocation?.disableMyLocation()
        map.onPause()
        val c = map.mapCenter
        getSharedPreferences("camera", MODE_PRIVATE).edit()
            .putFloat("lat", c.latitude.toFloat())
            .putFloat("lon", c.longitude.toFloat())
            .putFloat("zoom", map.zoomLevelDouble.toFloat())
            .apply()
        super.onPause()
    }

    // ---------------------------------------------------------------- viewport & HUD

    private fun scheduleViewport() {
        handler.removeCallbacks(viewportRunnable)
        handler.postDelayed(viewportRunnable, 350)
    }

    private fun onViewportSettled() {
        if (map.width == 0) { scheduleViewport(); return }
        val bb = map.boundingBox
        RoadRepo.requestViewport(bb.latSouth, bb.lonWest, bb.latNorth, bb.lonEast, map.zoomLevelDouble)
        updateHud()
    }

    private fun updateHud() {
        if (map.width == 0) return
        val bb = map.boundingBox
        val st = RoadRepo.statsIn(bb.latSouth, bb.lonWest, bb.latNorth, bb.lonEast)
        val total = st[0]
        val driven = st[1]
        if (total > 0) {
            val pct = driven / total * 100
            pctText.text = String.format(Locale.US, "%.1f%%", pct)
            progress.progress = (pct * 10).toInt()
            viewKmText.text = "${Format.km(driven)} of ${Format.km(total)} in view"
        } else {
            pctText.text = "—"
            progress.progress = 0
            viewKmText.text = if (map.zoomLevelDouble < 13) "Zoom in to load roads" else "No roads loaded here yet"
        }
        val session = if (RoadRepo.tracking) " · this drive +${Format.km(RoadRepo.sessionNewMeters)}" else ""
        totalText.text = "Total discovered: ${Format.km(RoadRepo.drivenMeters)}$session"

        val status = when {
            RoadRepo.lastError != null -> RoadRepo.lastError
            RoadRepo.pendingFetches > 0 -> "Downloading roads… (${RoadRepo.pendingFetches} areas left)"
            else -> null
        }
        statusText.text = status
        statusText.visibility = if (status == null) View.GONE else View.VISIBLE

        // Keep the screen on while riding/driving so a mounted phone stays readable.
        if (RoadRepo.tracking) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        updateSpeed()

        trackBtn.setImageResource(if (RoadRepo.tracking) R.drawable.ic_stop else R.drawable.ic_play)
        trackBtn.contentDescription = getString(if (RoadRepo.tracking) R.string.stop_tracking else R.string.start_tracking)
    }

    private fun updateSpeed() {
        speedText.text = if (RoadRepo.tracking && RideStats.hasLiveSpeed) "${Math.round(RideStats.speedMs * 3.6)}" else "—"
        val best = RideStats.bestSpeed()
        val ride = RideStats.rideTopSpeed
        topSpeedText.text = buildString {
            append("TOP ").append(if (best > 0) Format.speed(best) else "—")
            if (RoadRepo.tracking && ride > 0) append("  ·  ride ").append(Format.speed(ride))
        }
    }

    private fun applyMode() {
        gauge.visibility = if (RideStats.motoMode) View.VISIBLE else View.GONE
        LeanSensor.refresh()
        updateSpeed()
    }

    private fun showRecord(msg: String) {
        flashMeters = 0.0
        flashText.text = msg
        flashText.setTextColor(0xFFFF7A1A.toInt())
        flashText.animate().cancel()
        flashText.alpha = 1f
        handler.removeCallbacks(flashFade)
        handler.postDelayed(flashFade, 3500)
        updateSpeed()
    }

    private fun showFlash(meters: Double) {
        flashMeters += meters
        flashText.setTextColor(Color.WHITE)
        flashText.text = "NEW ROAD  +${Format.km(flashMeters)}"
        flashText.animate().cancel()
        flashText.alpha = 1f
        handler.removeCallbacks(flashFade)
        handler.postDelayed(flashFade, 2500)
    }

    // ---------------------------------------------------------------- actions

    private fun hasFineLocation() =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun onTrackPressed() {
        if (RoadRepo.tracking) {
            stopService(Intent(this, TrackingService::class.java))
            return
        }
        val needed = ArrayList<String>()
        if (!hasFineLocation()) {
            needed += Manifest.permission.ACCESS_FINE_LOCATION
            needed += Manifest.permission.ACCESS_COARSE_LOCATION
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) needed += Manifest.permission.POST_NOTIFICATIONS
        if (needed.isNotEmpty()) {
            startAfterPermission = true
            requestPermissions(needed.toTypedArray(), REQ_PERMS)
            return
        }
        startTracking()
    }

    private fun startTracking() {
        val lm = getSystemService(LocationManager::class.java)
        if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            AlertDialog.Builder(this)
                .setTitle("Turn on location")
                .setMessage("GPS is off. Turn on location so Road Discover can see which roads you drive.")
                .setPositiveButton("Open settings") { _, _ -> startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        startForegroundService(Intent(this, TrackingService::class.java))
        enableMyLocation()
        recenter()
    }

    private fun recenter() {
        val overlay = myLocation
        if (overlay == null) {
            Toast.makeText(this, "Location permission needed", Toast.LENGTH_SHORT).show()
            return
        }
        overlay.enableFollowLocation()
        overlay.myLocation?.let { map.controller.animateTo(it) }
        if (map.zoomLevelDouble < 14) map.controller.setZoom(16.0)
    }

    private fun showMenu(anchor: View) {
        val menu = PopupMenu(this, anchor)
        menu.menu.add(0, 3, 0, "Motorcycle mode").apply { isCheckable = true; isChecked = RideStats.motoMode }
        if (RideStats.motoMode) {
            menu.menu.add(0, 4, 1, "Calibrate lean angle")
            menu.menu.add(0, 5, 2, "Flip lean direction")
        }
        menu.menu.add(0, 6, 3, "Records")
        menu.menu.add(0, 1, 4, "How it works")
        menu.menu.add(0, 2, 5, "Reset road progress")
        menu.menu.add(0, 7, 6, "Reset records")
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                3 -> {
                    RideStats.motoMode = !RideStats.motoMode
                    applyMode()
                    if (RideStats.motoMode && !LeanSensor.calibrated) calibrateLean()
                }
                4 -> calibrateLean()
                5 -> {
                    LeanSensor.invertDirection()
                    Toast.makeText(this, "Lean direction flipped", Toast.LENGTH_SHORT).show()
                }
                6 -> showRecords()
                7 -> AlertDialog.Builder(this)
                    .setTitle("Reset records?")
                    .setMessage("Top speeds and lean angle records will be cleared.")
                    .setPositiveButton("Reset") { _, _ -> RideStats.resetRecords(); updateSpeed() }
                    .setNegativeButton("Cancel", null)
                    .show()
                1 -> AlertDialog.Builder(this)
                    .setTitle("Road Discover")
                    .setMessage(
                        "Press ▶ and drive. Roads around you are downloaded from OpenStreetMap and drawn in grey. " +
                            "Every stretch you drive turns white, and the percentage shows how much of the roads " +
                            "in view you've explored.\n\nTracking keeps running with the screen off — stop it from " +
                            "the ■ button or the notification.\n\nScroll around and zoom in to preview roads anywhere.\n\n" +
                            "MOTORCYCLE MODE: mount the phone firmly, sit on the bike upright and calibrate (long-press " +
                            "the gauge to recalibrate). Lean is measured with the gyroscope combined with your speed and " +
                            "turn rate, so it stays correct in corners where a simple tilt sensor reads 0°. A lean only " +
                            "counts as a record above 20 km/h and when held for half a second. Top speed needs two " +
                            "consecutive accurate GPS readings.\n\nRide safely and within the law — records are for fun."
                    )
                    .setPositiveButton("OK", null)
                    .show()
                2 -> AlertDialog.Builder(this)
                    .setTitle("Reset progress?")
                    .setMessage("All driven roads will turn grey again. This can't be undone.")
                    .setPositiveButton("Reset") { _, _ -> RoadRepo.resetProgress() }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
            true
        }
        menu.show()
    }

    private fun calibrateLean() {
        val dialog = AlertDialog.Builder(this)
            .setTitle("Calibrating lean angle")
            .setMessage("Sit on the bike and hold it upright (not on the side stand) and still for 2 seconds…")
            .setCancelable(false)
            .show()
        LeanSensor.calibrate(rightAxisForScreen()) { ok ->
            dialog.dismiss()
            if (ok) {
                Toast.makeText(this, "Lean angle calibrated", Toast.LENGTH_SHORT).show()
            } else {
                AlertDialog.Builder(this)
                    .setTitle("Calibration failed")
                    .setMessage(
                        if (!LeanSensor.hasGyro && !packageManager.hasSystemFeature(PackageManager.FEATURE_SENSOR_ACCELEROMETER))
                            "This phone has no motion sensors."
                        else "The phone moved too much. Make sure it's firmly mounted, keep the bike still (engine off helps) and try again."
                    )
                    .setPositiveButton("Try again") { _, _ -> calibrateLean() }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
        if (!LeanSensor.hasGyro) {
            Toast.makeText(this, "No gyroscope: lean will be estimated from GPS (less precise)", Toast.LENGTH_LONG).show()
        }
    }

    /** Rider's right in phone sensor coordinates, from how the screen is currently rotated. */
    private fun rightAxisForScreen(): DoubleArray {
        val rotation = if (Build.VERSION.SDK_INT >= 30) display?.rotation ?: Surface.ROTATION_0
        else @Suppress("DEPRECATION") windowManager.defaultDisplay.rotation
        return when (rotation) {
            Surface.ROTATION_90 -> doubleArrayOf(0.0, -1.0, 0.0)
            Surface.ROTATION_180 -> doubleArrayOf(-1.0, 0.0, 0.0)
            Surface.ROTATION_270 -> doubleArrayOf(0.0, 1.0, 0.0)
            else -> doubleArrayOf(1.0, 0.0, 0.0)
        }
    }

    private fun showRecords() {
        val fmt = java.text.SimpleDateFormat("d MMM yyyy", Locale.getDefault())
        fun line(label: String, key: String, deg: Boolean): String {
            val r = RideStats.record(key) ?: return "$label: —"
            val v = if (deg) "${r.value.toInt()}°" else Format.speed(r.value)
            return "$label: $v  (${fmt.format(java.util.Date(r.time))})"
        }
        val msg = "MOTORCYCLE\n" +
            line("Top speed", "moto_speed", false) + "\n" +
            line("Max lean left", RideStats.LEFT_KEY, true) + "\n" +
            line("Max lean right", RideStats.RIGHT_KEY, true) + "\n\n" +
            "CAR\n" + line("Top speed", "car_speed", false) + "\n\n" +
            "ROADS\nTotal discovered: ${Format.km(RoadRepo.drivenMeters)}"
        AlertDialog.Builder(this).setTitle("Records").setMessage(msg).setPositiveButton("OK", null).show()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_PERMS) return
        if (hasFineLocation()) {
            enableMyLocation()
            if (startAfterPermission) startTracking()
        } else if (startAfterPermission) {
            Toast.makeText(this, "Precise location is needed to track roads", Toast.LENGTH_LONG).show()
        }
        startAfterPermission = false
    }

    // ---------------------------------------------------------------- player marker

    private fun arrowBitmap(): Bitmap {
        val px = (34 * resources.displayMetrics.density).toInt()
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val path = Path().apply {
            moveTo(px * 0.5f, px * 0.06f)
            lineTo(px * 0.86f, px * 0.9f)
            lineTo(px * 0.5f, px * 0.7f)
            lineTo(px * 0.14f, px * 0.9f)
            close()
        }
        c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFF7A1A.toInt() })
        c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = px * 0.06f; strokeJoin = Paint.Join.ROUND
        })
        return bmp
    }

    private fun dotBitmap(): Bitmap {
        val px = (22 * resources.displayMetrics.density).toInt()
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val r = px / 2f
        c.drawCircle(r, r, r * 0.8f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFF7A1A.toInt() })
        c.drawCircle(r, r, r * 0.8f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = px * 0.1f
        })
        return bmp
    }
}
