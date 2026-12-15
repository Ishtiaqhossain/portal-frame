package com.portalhacks.frame

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import java.lang.ref.WeakReference

/**
 * Floating "Back to Frame" pill shown only while the user visits Android's system Settings or
 * Wi-Fi picker from a device without a system navigation bar. Auto-hides on return or after
 * [AUTO_HIDE_MS] so it can never stay stranded over other apps.
 */
internal object ReturnOverlay {
    private const val TAG = "PortalFrame"
    private const val AUTO_HIDE_MS = 5 * 60 * 1000L

    private val handler = Handler(Looper.getMainLooper())
    private var viewRef: WeakReference<View>? = null
    private var wmRef: WeakReference<WindowManager>? = null
    private val autoHide = Runnable { hide() }

    /**
     * Show the overlay pill. Returns `true` if attached, or `false` if overlay permission is
     * missing or attaching failed.
     */
    fun show(
        ctx: Context,
        returnTo: Class<out Activity> = SettingsActivity::class.java,
    ): Boolean {
        val app = ctx.applicationContext
        if (!Settings.canDrawOverlays(app)) {
            return false
        }
        hide()

        val manager = app.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false
        val pill = buildPill(app, returnTo)
        val params = buildLayoutParams(app)
        return try {
            manager.addView(pill, params)
            wmRef = WeakReference(manager)
            viewRef = WeakReference(pill)
            handler.postDelayed(autoHide, AUTO_HIDE_MS)
            true
        } catch (e: WindowManager.BadTokenException) {
            Log.w(TAG, "could not attach return overlay", e)
            false
        } catch (e: SecurityException) {
            Log.w(TAG, "overlay permission denied", e)
            false
        }
    }

    fun hide() {
        handler.removeCallbacks(autoHide)
        val v = viewRef?.get()
        val wm = wmRef?.get()
        viewRef = null
        wmRef = null
        if (v != null && wm != null) {
            try {
                wm.removeView(v)
            } catch (_: IllegalArgumentException) {
                // Already detached.
            }
        }
    }

    private fun buildPill(
        app: Context,
        returnTo: Class<out Activity>,
    ): TextView =
        TextView(app).apply {
            text = "← Back to Frame"
            setTextColor(Ui.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Ui.bold(app)
            val padH = Ui.dp(app, 18)
            val padV = Ui.dp(app, 10)
            setPadding(padH, padV, padH, padV)
            background =
                Ui.roundRect(Ui.BLUE, Ui.dp(app, 24)).apply {
                    setStroke(Ui.dp(app, 1), 0x66FFFFFF)
                }
            elevation = Ui.dp(app, 8).toFloat()
            setOnClickListener {
                hide()
                val intent =
                    Intent(app, returnTo).apply {
                        addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
                        )
                    }
                app.startActivity(intent)
            }
        }

    private fun buildLayoutParams(app: Context): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            x = Ui.dp(app, 24)
            y = Ui.dp(app, 24)
        }
}
