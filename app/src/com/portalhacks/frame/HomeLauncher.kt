package com.portalhacks.frame

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * Helpers for opt-in dedicated Home-launcher mode (for touch photo frames without a separate
 * launcher). The `HomeLauncherActivity` manifest alias starts disabled so Meta Portal installs
 * keep their existing launcher and never trigger Android's Home picker unless opted in.
 */
internal object HomeLauncher {
    private const val ALIAS_CLASS = "com.portalhacks.frame.HomeLauncherActivity"

    fun component(ctx: Context): ComponentName = ComponentName(ctx.packageName, ALIAS_CLASS)

    /** True when the Home-launcher alias has been explicitly enabled. */
    fun isEnabled(ctx: Context): Boolean =
        ctx.packageManager.getComponentEnabledSetting(component(ctx)) ==
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    /** Enable or disable the `CATEGORY_HOME` alias without killing the running app. */
    fun setEnabled(
        ctx: Context,
        enabled: Boolean,
    ) {
        val state =
            if (enabled) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
        ctx.packageManager.setComponentEnabledSetting(
            component(ctx),
            state,
            PackageManager.DONT_KILL_APP,
        )
    }

    /** True if Frame is currently resolved as the device's default Home activity. */
    fun isDefaultHome(ctx: Context): Boolean {
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolved =
            ctx.packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
                ?: return false
        return resolved.activityInfo?.packageName == ctx.packageName
    }

    /** True when the slideshow is acting as a dedicated Home launcher rather than a screensaver. */
    fun isHomeLaunch(
        ctx: Context,
        intent: Intent?,
    ): Boolean = intent?.hasCategory(Intent.CATEGORY_HOME) == true || isDefaultHome(ctx)
}
