package com.portalhacks.frame

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.res.Configuration
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.portalhacks.frame.AlbumRetryTracker.Outcome
import java.io.IOException
import java.util.Collections

/**
 * The live slideshow screensaver (and optional Home launcher), hosted in Jetpack Compose.
 *
 * The slideshow's rendering is a deeply imperative, custom-animated View stack —
 * crossfading [android.widget.ImageView]s, a [android.animation.ValueAnimator]
 * Ken Burns engine, a `Canvas` shimmer, an `ImageSpan` weather glyph, distance-based
 * touch gestures — exactly the case Compose's `AndroidView` interop exists for. So we
 * keep the battle-tested [SlideshowController] and bridge it into `setContent`, rather
 * than re-deriving the animation engine in Compose (which would risk regressing the
 * marquee features for no user-facing gain). The album fetch/cache/refresh and
 * night-dimming logic live here in Kotlin.
 */
class SlideshowComposeActivity : ComponentActivity() {
    private lateinit var loader: ImageLoader
    private lateinit var controller: SlideshowController
    private val handler = Handler(Looper.getMainLooper())

    private var currentAlbums: List<String> = emptyList()
    private var currentSlideKeys: List<String> = ArrayList()
    private var homeMode = false
    private var resumed = false
    private var settingsDirty = false
    private val retryTracker = AlbumRetryTracker()
    private val inFlightAlbums: MutableSet<String> = Collections.synchronizedSet(HashSet())

    private val backCallback =
        object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                // Swallow Back only when acting as the dedicated Home launcher.
            }
        }

    private val prefsListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key != null && isControllerSettingKey(key)) {
                settingsDirty = true
            }
        }

    // "AirDrop for Portal": photos arrive via the always-on DropServerService, which
    // broadcasts ACTION_UPLOAD when one lands so we can show it immediately.
    private var uploadReceiverRegistered = false
    private val uploadReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                c: Context?,
                i: Intent?,
            ) {
                onLocalUploadChanged()
            }
        }

    private val sensorManager by lazy { getSystemService(SENSOR_SERVICE) as SensorManager }
    private val lightSensor: Sensor? by lazy { sensorManager.getDefaultSensor(Sensor.TYPE_LIGHT) }

    // Low-light "clock only" mode (mirrors the Portal night-mode option). When enabled and the
    // room is dark, drop to a clock-only screen; restore the photos when the light returns.
    private val lightListener =
        object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                val lux = e.values.firstOrNull() ?: return
                when {
                    lux <= LOW_LUX -> controller.setClockOnly(true)
                    lux >= HIGH_LUX -> controller.setClockOnly(false)
                }
            }

            override fun onAccuracyChanged(
                s: Sensor?,
                accuracy: Int,
            ) {
                // Accuracy changes do not affect lux threshold checks.
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                or WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                or WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD,
        )
        // Honor the device's own brightness: don't override the window brightness, so the
        // system's adaptive/manual brightness (and its light sensor) governs the frame.
        window.attributes =
            window.attributes.apply {
                screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }

        homeMode = HomeLauncher.isHomeLaunch(this, intent)
        backCallback.isEnabled = homeMode
        onBackPressedDispatcher.addCallback(this, backCallback)

        getSharedPreferences(ConfigReceiver.PREFS, MODE_PRIVATE)
            .registerOnSharedPreferenceChangeListener(prefsListener)

        loader = ImageLoader(this)
        // Run the LAN photo-drop server as an always-on foreground service so phones can
        // push photos anytime, not just while this slideshow is on screen.
        DropServerService.start(this)
        // Build the slideshow's View hierarchy, then host it inside Compose.
        val root = FrameLayout(this)
        controller =
            SlideshowController(this, root, loader).apply {
                setOnDismiss {
                    // In screensaver mode, tap dismisses the dream back to whatever app was open
                    // (issue #3). In dedicated Home-launcher mode, ignore accidental single taps.
                    if (!homeMode) {
                        finishAndRemoveTask()
                    }
                }
                // Long-press the slideshow to reach the setup/settings screen.
                setOnSettings {
                    startActivity(Intent(this@SlideshowComposeActivity, SettingsActivity::class.java))
                }
            }
        setContent {
            AndroidView(factory = { root }, modifier = Modifier.fillMaxSize())
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        homeMode = HomeLauncher.isHomeLaunch(this, intent)
        backCallback.isEnabled = homeMode
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            )
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::controller.isInitialized) {
            controller.onScreenConfigChanged()
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        homeMode = HomeLauncher.isHomeLaunch(this, intent)
        backCallback.isEnabled = homeMode
        ReturnOverlay.hide()
        if (settingsDirty) {
            settingsDirty = false
            recreate()
            return
        }
        retryTracker.reset()
        // Clear any photo retained from a previous run so re-entering the frame
        // doesn't flash the old image before the first new frame loads.
        controller.blank()
        controller.applyClockTransform()
        val prefs = getSharedPreferences(ConfigReceiver.PREFS, MODE_PRIVATE)
        controller.setNote(prefs.getString(ConfigReceiver.KEY_NOTE, "") ?: "")
        sensorManager.unregisterListener(lightListener)
        val low = lightSensor
        val lowLight = prefs.getBoolean(ConfigReceiver.KEY_CLOCK_LOW_LIGHT, ConfigReceiver.DEFAULT_CLOCK_LOW_LIGHT)
        if (lowLight && low != null) {
            sensorManager.registerListener(lightListener, low, SensorManager.SENSOR_DELAY_NORMAL)
        } else {
            controller.setClockOnly(false)
        }
        currentAlbums = Albums.enabled(prefs)
        DropServerService.start(this)
        if (!uploadReceiverRegistered) {
            val filter = IntentFilter(DropServerService.ACTION_UPLOAD)
            ContextCompat.registerReceiver(this, uploadReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            uploadReceiverRegistered = true
        }
        val local = LocalUploads.slides(this)
        val initial = currentAlbums.flatMap { AlbumCache.read(prefs, it) ?: emptyList() } + local
        if (currentAlbums.isEmpty() && local.isEmpty()) {
            currentSlideKeys = ArrayList()
            controller.resetToSamples()
            return
        }
        if (initial.isNotEmpty()) {
            currentSlideKeys = slideKeysOf(initial)
            val newest = local.firstOrNull()?.id
            if (newest != null) {
                controller.setItemsShowing(initial, newest, instant = true)
            } else {
                controller.setItems(initial)
            }
        } else {
            currentSlideKeys = ArrayList()
            controller.setStatusHint("Loading photos…")
        }
        fetchAlbums(currentAlbums, initial.isEmpty())
        handler.removeCallbacks(refreshTick)
        handler.postDelayed(refreshTick, REFRESH_INTERVAL_MS)
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        retryTracker.onTimerCancelled()
        sensorManager.unregisterListener(lightListener)
        handler.removeCallbacks(refreshTick)
        handler.removeCallbacks(retryTick)
        if (uploadReceiverRegistered) {
            unregisterReceiver(uploadReceiver)
            uploadReceiverRegistered = false
        }
        controller.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        getSharedPreferences(ConfigReceiver.PREFS, MODE_PRIVATE)
            .unregisterOnSharedPreferenceChangeListener(prefsListener)
        handler.removeCallbacksAndMessages(null)
        if (::controller.isInitialized) {
            controller.shutdown()
        }
        if (::loader.isInitialized) {
            loader.shutdown()
        }
    }

    /**
     * A phone just pushed photo(s) over the LAN — fold them into the slideshow and jump
     * straight to the newest one (the in-room "tada"), instead of waiting for the rotation.
     */
    private fun onLocalUploadChanged() {
        if (!resumed || !::controller.isInitialized) return
        val prefs = getSharedPreferences(ConfigReceiver.PREFS, MODE_PRIVATE)
        val local = LocalUploads.slides(this)
        val merged = currentAlbums.flatMap { AlbumCache.read(prefs, it) ?: emptyList() } + local
        if (merged.isEmpty()) return
        currentSlideKeys = slideKeysOf(merged)
        val newest = local.firstOrNull()?.id
        if (newest != null) {
            controller.setItemsShowing(merged, newest)
        } else {
            controller.setItems(merged)
        }
    }

    private val refreshTick =
        object : Runnable {
            override fun run() {
                if (!resumed) return
                fetchAlbums(currentAlbums, showHint = false)
                handler.postDelayed(this, REFRESH_INTERVAL_MS)
            }
        }

    private val retryTick =
        Runnable {
            val toRetry = retryTracker.onTimerFired(currentAlbums)
            if (resumed && toRetry.isNotEmpty()) {
                fetchAlbums(toRetry, showHint = currentSlideKeys.isEmpty())
            }
        }

    /**
     * Fetch [urls] in the background; cache each and re-apply the merged photo set as each
     * lands (only when playback-relevant metadata changed, to avoid flicker).
     */
    private fun fetchAlbums(
        urls: List<String>,
        showHint: Boolean,
    ) {
        val prefs = getSharedPreferences(ConfigReceiver.PREFS, MODE_PRIVATE)
        for (url in urls) {
            if (!inFlightAlbums.add(url)) continue
            val submitted =
                loader.runIo {
                    val outcome =
                        try {
                            val album = PhotoSources.fetch(url)
                            if (album.slides.isNotEmpty()) AlbumCache.write(prefs, url, album.slides, album.title)
                            Outcome.OK
                        } catch (e: IOException) {
                            Log.e(TAG, "album fetch network error: ${e.message}")
                            Outcome.NETWORK_ERROR
                        } catch (e: Exception) {
                            Log.e(TAG, "album fetch error", e)
                            Outcome.PERMANENT_ERROR
                        } finally {
                            inFlightAlbums.remove(url)
                        }
                    runOnUiThread {
                        if (!resumed || isDestroyed || url !in currentAlbums) return@runOnUiThread
                        retryTracker.record(url, outcome)?.let { handler.postDelayed(retryTick, it) }
                        rebuildFromCaches(showHint || currentSlideKeys.isEmpty())
                    }
                }
            if (!submitted) inFlightAlbums.remove(url)
        }
    }

    /** Recompute the slideshow from all albums' caches and apply it if it changed. */
    private fun rebuildFromCaches(showHint: Boolean) {
        val prefs = getSharedPreferences(ConfigReceiver.PREFS, MODE_PRIVATE)
        if (currentAlbums != Albums.enabled(prefs)) {
            return // the playing album set changed while fetching
        }
        val merged =
            currentAlbums.flatMap { AlbumCache.read(prefs, it) ?: emptyList() } +
                LocalUploads.slides(this)
        if (merged.isEmpty()) {
            if (showHint) controller.setStatusHint("Couldn't load photos — retrying later")
            return
        }
        val keys = slideKeysOf(merged)
        if (keys != currentSlideKeys) {
            currentSlideKeys = keys
            val cur = controller.currentId()
            if (cur != null && merged.any { it.id == cur }) {
                controller.setItemsShowing(merged, cur, instant = true)
            } else {
                controller.setItems(merged)
            }
        }
    }

    companion object {
        private const val TAG = "PortalFrame"
        private const val REFRESH_INTERVAL_MS = 20 * 60 * 1000L // 20 min

        // Lux thresholds for clock-only mode, with hysteresis to avoid flicker near the edge.
        private const val LOW_LUX = 8f
        private const val HIGH_LUX = 25f

        private val NON_RECREATE_KEYS =
            setOf(
                ConfigReceiver.KEY_ALBUM,
                ConfigReceiver.KEY_ALBUMS,
                ConfigReceiver.KEY_ALBUMS_DISABLED,
                ConfigReceiver.KEY_GUARD,
                ConfigReceiver.KEY_DROP_TOKEN,
                ConfigReceiver.KEY_NOTE,
                ConfigReceiver.KEY_NOTE_DX,
                ConfigReceiver.KEY_NOTE_DY,
                ConfigReceiver.KEY_CLOCK_DX,
                ConfigReceiver.KEY_CLOCK_DY,
                ConfigReceiver.KEY_CLOCK_SCALE,
            )

        private fun isControllerSettingKey(key: String): Boolean =
            !key.startsWith("album_cache_") &&
                key !in NON_RECREATE_KEYS

        private fun slideKeysOf(slides: List<Slide>): List<String> =
            ArrayList<String>(slides.size).apply {
                for (s in slides) {
                    add("${s.id}|${s.videoUrl.orEmpty()}|${s.portrait}")
                }
            }
    }
}
