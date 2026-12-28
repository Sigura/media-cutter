package com.mediacutter.ui.combine

import android.os.Build
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

@Composable
actual fun screenHeight(): Int {
    val context = LocalContext.current
    return remember(context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds.height()
        } else {
            context.resources.displayMetrics.heightPixels
        }
    }
}
