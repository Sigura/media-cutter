// SHIM: on Android KeyEvent.nativeKeyEvent is android.view.KeyEvent; desktop Compose types it as Any.
package com.mediacutter.ui.cut

internal val Any.repeatCount: Int get() = (this as android.view.KeyEvent).repeatCount
