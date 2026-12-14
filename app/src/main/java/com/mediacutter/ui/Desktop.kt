package com.mediacutter.ui

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration

/** Samsung DeX, Chromebook and Android TV detection (Media Viewer README §3.9). */
object Desktop {
    fun isTv(context: Context): Boolean =
        context.getSystemService(UiModeManager::class.java)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION

    fun isDesktop(context: Context): Boolean =
        isDex(context.resources.configuration) || context.packageManager.hasSystemFeature(PackageManager.FEATURE_PC)

    /** Samsung's own flag, read by reflection: `semDesktopModeEnabled == SEM_DESKTOP_MODE_ENABLED`. */
    fun isDex(c: Configuration): Boolean = try {
        val cls = c.javaClass
        cls.getField("semDesktopModeEnabled").getInt(c) == cls.getField("SEM_DESKTOP_MODE_ENABLED").getInt(null)
    } catch (e: Exception) {
        false
    }
}
