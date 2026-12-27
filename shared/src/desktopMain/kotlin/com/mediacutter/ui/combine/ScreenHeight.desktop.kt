package com.mediacutter.ui.combine

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import java.awt.GraphicsEnvironment

/** The main display's height in device pixels (AWT reports it scaled on HiDPI screens). */
@Composable
actual fun screenHeight(): Int = remember {
    val c = GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration
    Math.round(c.bounds.height * c.defaultTransform.scaleY).toInt()
}
