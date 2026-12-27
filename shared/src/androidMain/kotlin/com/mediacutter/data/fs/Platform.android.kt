package com.mediacutter.data.fs

import android.os.SystemClock

internal actual fun platformLog(tag: String, msg: String, e: Throwable?) {
    android.util.Log.w(tag, msg, e)
}

actual fun uptimeMillis(): Long = SystemClock.uptimeMillis()
