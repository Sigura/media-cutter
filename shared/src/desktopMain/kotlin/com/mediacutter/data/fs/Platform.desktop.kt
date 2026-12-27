package com.mediacutter.data.fs

internal actual fun platformLog(tag: String, msg: String, e: Throwable?) {
    System.err.println("W/$tag: $msg")
    e?.printStackTrace()
}

actual fun uptimeMillis(): Long = System.nanoTime() / 1_000_000
