package com.mediacutter.data.fs

const val TAG = "MediaCutter"

/** Logging through the platform: logcat on Android, stderr on the desktop. */
object Log {
    fun w(tag: String, msg: String, e: Throwable? = null) = platformLog(tag, msg, e)
}

internal expect fun platformLog(tag: String, msg: String, e: Throwable?)

/** A monotonic clock in milliseconds, for durations. */
expect fun uptimeMillis(): Long
