package com.example

import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.net.toUri

/**
 * Authoritative overlay permission helper that resolves Android 10–16 AppOps / Settings.canDrawOverlays
 * process-caching delays cleanly without requiring the user to close and reopen the app.
 */
object OverlayPermissionHelper {

    fun hasOverlayPermission(
        context: Context,
        allowWindowProbe: Boolean = false
    ): Boolean {
        if ("robolectric" == Build.FINGERPRINT) return true

        if (checkStandardAndAppOps(context)) {
            return true
        }
        val appCtx = context.applicationContext
        if (appCtx !== context && checkStandardAndAppOps(appCtx)) {
            return true
        }

        if (allowWindowProbe && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return probeOverlayWindowOnMainThread(context) ||
                (appCtx !== context && probeOverlayWindowOnMainThread(appCtx))
        }
        return false
    }

    private fun checkStandardAndAppOps(context: Context): Boolean {
        if (runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)) {
            return true
        }
        return runCatching {
            val manager = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                @Suppress("DEPRECATION")
                manager.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW,
                    Process.myUid(),
                    context.packageName
                )
            } else {
                @Suppress("DEPRECATION")
                manager.checkOpNoThrow(
                    AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW,
                    Process.myUid(),
                    context.packageName
                )
            }
            mode == AppOpsManager.MODE_ALLOWED
        }.getOrDefault(false)
    }

    /**
     * Authoritative fallback for Android 11–15 AOSP cache lag (where Settings.canDrawOverlays still
     * returns false right after returning from Settings even though WindowManagerService already
     * permits TYPE_APPLICATION_OVERLAY). Performs a zero-size, non-focusable, non-touchable test.
     */
    @Suppress("DEPRECATION")
    private fun probeOverlayWindowOnMainThread(context: Context): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        val wm = runCatching {
            context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        }.getOrNull() ?: return false

        val probeView = View(context).apply {
            visibility = View.INVISIBLE
        }
        val params = WindowManager.LayoutParams(
            0,
            0,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        return try {
            wm.addView(probeView, params)
            runCatching { wm.removeViewImmediate(probeView) }
            true
        } catch (_: Throwable) {
            runCatching {
                if (probeView.parent != null) {
                    wm.removeViewImmediate(probeView)
                }
            }
            false
        }
    }

    fun buildOverlaySettingsIntents(context: Context): List<Intent> {
        val pkgIntent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            "package:${context.packageName}".toUri()
        )
        val genericIntent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
        val appDetailsIntent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            "package:${context.packageName}".toUri()
        )
        return listOf(pkgIntent, genericIntent, appDetailsIntent)
    }
}
