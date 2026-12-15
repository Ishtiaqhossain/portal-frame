package com.portalhacks.frame

import android.content.Context
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.os.Handler
import android.util.Log
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import androidx.core.net.toUri
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Self-contained muted video player layered inside [SlideshowController]'s view stack.
 * Handles HTTPS redirect resolution, `=m22` -> `=m18` fallback across both probing and
 * [MediaPlayer] errors, progress-based stall detection, and off-UI-thread teardown.
 */
internal class VideoSlidePlayer(
    private val context: Context,
    private val handler: Handler,
) {
    interface Callbacks {
        fun onStarted()

        fun onCompleted()

        fun onFailed()
    }

    private data class Attempt(
        val candidates: List<String>,
        val idx: Int,
        val gen: Long,
        val fadeMs: Long,
        val loopSingle: Boolean,
    )

    val container: FrameLayout
    private val textureView: TextureView
    private val io: ExecutorService = Executors.newSingleThreadExecutor()

    private var mediaPlayer: MediaPlayer? = null
    private var surface: Surface? = null
    private var pendingStart: (() -> Unit)? = null
    private var activeCallbacks: Callbacks? = null
    private var activeAttempt: Attempt? = null

    private var playGen = 0L
    private var screenW = 0
    private var screenH = 0
    private var videoW = 0
    private var videoH = 0
    private var playing = false
    private var prepared = false
    private var lastPosMs = -1
    private var stalledTicks = 0

    val isActive: Boolean get() = playing

    private val watchdog = Runnable { onWatchdogTick() }

    init {
        container =
            FrameLayout(context).apply {
                setBackgroundColor(Color.BLACK)
                layoutParams =
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    )
                alpha = 0f
                visibility = View.GONE
            }
        textureView =
            TextureView(context).apply {
                layoutParams =
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        Gravity.CENTER,
                    )
                surfaceTextureListener = SurfaceListener()
            }
        container.addView(textureView)
    }

    /** Start muted playback of [videoUrl], trying each stream candidate before failing. */
    fun play(
        videoUrl: String,
        reqW: Int,
        reqH: Int,
        fadeMs: Long,
        loopSingle: Boolean,
        callbacks: Callbacks,
    ) {
        stop(keepBackdrop = playing)
        screenW = reqW
        screenH = reqH
        playing = true
        activeCallbacks = callbacks
        tryCandidate(
            Attempt(
                candidates = VideoStreamResolver.candidates(videoUrl),
                idx = 0,
                gen = playGen,
                fadeMs = fadeMs,
                loopSingle = loopSingle,
            ),
        )
    }

    /** Update the container dimensions after an orientation change. */
    fun updateScreenSize(
        w: Int,
        h: Int,
    ) {
        screenW = w
        screenH = h
        if (playing) {
            applyVideoLayout()
        }
    }

    /** Stop playback, release the player off the UI thread, and hide the video layer. */
    fun stop(keepBackdrop: Boolean = false) {
        playGen++
        handler.removeCallbacks(watchdog)
        pendingStart = null
        activeCallbacks = null
        activeAttempt = null
        playing = false
        prepared = false
        videoW = 0
        videoH = 0
        lastPosMs = -1
        stalledTicks = 0
        releasePlayerAsync()
        container.animate().cancel()
        if (!keepBackdrop) {
            container.alpha = 0f
            container.visibility = View.GONE
        }
    }

    /** Stop playback and shut down the dedicated background executor. */
    fun shutdown() {
        stop(keepBackdrop = false)
        io.shutdown()
    }

    private fun tryCandidate(attempt: Attempt) {
        if (attempt.gen != playGen || io.isShutdown) return
        pendingStart = null
        releasePlayerAsync()
        prepared = false
        lastPosMs = -1
        stalledTicks = 0
        if (attempt.idx >= attempt.candidates.size) {
            val cb = activeCallbacks
            stop(keepBackdrop = false)
            cb?.onFailed()
            return
        }
        activeAttempt = attempt
        handler.removeCallbacks(watchdog)
        handler.postDelayed(watchdog, PREPARE_TIMEOUT_MS)
        io.tryExecute {
            val streamUrl = VideoStreamResolver.resolve(attempt.candidates[attempt.idx])
            handler.post {
                if (attempt !== activeAttempt || attempt.gen != playGen) return@post
                if (streamUrl == null) {
                    tryCandidate(attempt.copy(idx = attempt.idx + 1))
                    return@post
                }
                if (container.visibility != View.VISIBLE) {
                    container.alpha = 0f
                    container.visibility = View.VISIBLE
                }
                val begin = {
                    if (attempt === activeAttempt && attempt.gen == playGen) {
                        preparePlayer(streamUrl, attempt)
                    }
                }
                if (textureView.isAvailable && surface != null) begin() else pendingStart = begin
            }
        }
    }

    private fun preparePlayer(
        streamUrl: String,
        attempt: Attempt,
    ) {
        val activeSurface = surface ?: return
        releasePlayerAsync()
        val mp = MediaPlayer()
        mediaPlayer = mp
        try {
            mp.setSurface(activeSurface)
            mp.setVolume(0f, 0f)
            mp.setDataSource(context, streamUrl.toUri(), mapOf("User-Agent" to ImageLoader.UA))
            wirePlayerListeners(mp, attempt)
            mp.prepareAsync()
        } catch (e: IOException) {
            Log.w(TAG, "video setDataSource failed: ${e.message}")
            tryCandidate(attempt.copy(idx = attempt.idx + 1))
        } catch (e: IllegalStateException) {
            Log.w(TAG, "video prepare state error: ${e.message}")
            tryCandidate(attempt.copy(idx = attempt.idx + 1))
        } catch (e: SecurityException) {
            Log.w(TAG, "video security error: ${e.message}")
            tryCandidate(attempt.copy(idx = attempt.idx + 1))
        }
    }

    private fun wirePlayerListeners(
        mp: MediaPlayer,
        attempt: Attempt,
    ) {
        mp.setOnVideoSizeChangedListener { _, w, h ->
            if (attempt !== activeAttempt || attempt.gen != playGen) return@setOnVideoSizeChangedListener
            if (w > 0 && h > 0) {
                videoW = w
                videoH = h
                applyVideoLayout()
            }
        }
        mp.setOnPreparedListener { player ->
            if (attempt !== activeAttempt || attempt.gen != playGen) return@setOnPreparedListener
            prepared = true
            lastPosMs = -1
            stalledTicks = 0
            player.setVolume(0f, 0f)
            if (player.videoWidth > 0 && player.videoHeight > 0) {
                videoW = player.videoWidth
                videoH = player.videoHeight
                applyVideoLayout()
            }
            player.start()
            container.animate().alpha(1f).setDuration(attempt.fadeMs)
            handler.removeCallbacks(watchdog)
            handler.postDelayed(watchdog, STALL_POLL_MS)
            Log.i(TAG, "playing video (${player.videoWidth}x${player.videoHeight}, ${player.duration}ms)")
            activeCallbacks?.onStarted()
        }
        mp.setOnCompletionListener { player ->
            if (attempt !== activeAttempt || attempt.gen != playGen) return@setOnCompletionListener
            if (attempt.loopSingle) {
                lastPosMs = -1
                stalledTicks = 0
                player.seekTo(0)
                player.start()
                handler.removeCallbacks(watchdog)
                handler.postDelayed(watchdog, STALL_POLL_MS)
            } else {
                handler.removeCallbacks(watchdog)
                activeCallbacks?.onCompleted()
            }
        }
        mp.setOnErrorListener { _, what, extra ->
            Log.e(TAG, "MediaPlayer error ($what/$extra) on candidate #${attempt.idx}")
            if (attempt === activeAttempt && attempt.gen == playGen) {
                tryCandidate(attempt.copy(idx = attempt.idx + 1))
            }
            true
        }
    }

    private fun onWatchdogTick() {
        if (!playing) return
        val attempt = activeAttempt
        val mp = mediaPlayer
        if (!prepared || mp == null) {
            Log.w(TAG, "video prepare timed out")
            if (attempt != null) {
                tryCandidate(attempt.copy(idx = attempt.idx + 1))
            } else {
                val cb = activeCallbacks
                stop(keepBackdrop = false)
                cb?.onFailed()
            }
            return
        }
        val pos =
            try {
                mp.currentPosition
            } catch (_: IllegalStateException) {
                -1
            }
        if (pos > lastPosMs) {
            lastPosMs = pos
            stalledTicks = 0
            handler.removeCallbacks(watchdog)
            handler.postDelayed(watchdog, STALL_POLL_MS)
            return
        }
        stalledTicks++
        if (stalledTicks >= MAX_STALL_TICKS) {
            Log.w(TAG, "video playback stalled at ${pos}ms")
            if (attempt != null) {
                tryCandidate(attempt.copy(idx = attempt.idx + 1))
            } else {
                val cb = activeCallbacks
                stop(keepBackdrop = false)
                cb?.onFailed()
            }
        } else {
            handler.removeCallbacks(watchdog)
            handler.postDelayed(watchdog, STALL_POLL_MS)
        }
    }

    private fun applyVideoLayout() {
        if (min(videoW, videoH) <= 0 || min(screenW, screenH) <= 0) return
        val fit = ImageLoader.fitCenterRect(videoW, videoH, screenW, screenH)
        val targetW = max(1, fit.width().roundToInt())
        val targetH = max(1, fit.height().roundToInt())
        textureView.post {
            textureView.layoutParams = FrameLayout.LayoutParams(targetW, targetH, Gravity.CENTER)
        }
    }

    private fun releasePlayerAsync() {
        val mp = mediaPlayer ?: return
        mediaPlayer = null
        try {
            mp.setOnPreparedListener(null)
            mp.setOnCompletionListener(null)
            mp.setOnErrorListener(null)
            mp.setOnVideoSizeChangedListener(null)
            mp.setSurface(null)
        } catch (_: IllegalStateException) {
            // Player was already in error or released state.
        }
        val release = {
            try {
                mp.reset()
            } catch (_: IllegalStateException) {
                // Proceed straight to release.
            } finally {
                mp.release()
            }
        }
        if (!io.tryExecute(release)) {
            release()
        }
    }

    private inner class SurfaceListener : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(
            st: SurfaceTexture,
            width: Int,
            height: Int,
        ) {
            surface?.release()
            surface = Surface(st)
            val start = pendingStart
            pendingStart = null
            start?.invoke()
        }

        override fun onSurfaceTextureSizeChanged(
            st: SurfaceTexture,
            width: Int,
            height: Int,
        ) {
            if (playing) {
                applyVideoLayout()
            }
        }

        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
            pendingStart = null
            // Detach/stop MediaPlayer before releasing its Surface to avoid codec crashes.
            releasePlayerAsync()
            surface?.release()
            surface = null
            return true
        }

        override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
            // Frame rendered into TextureView; no per-frame action needed.
        }
    }

    companion object {
        private const val TAG = "PortalFrame"
        private const val PREPARE_TIMEOUT_MS = 25_000L
        private const val STALL_POLL_MS = 10_000L
        private const val MAX_STALL_TICKS = 2
    }
}
