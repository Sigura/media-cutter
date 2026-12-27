package com.mediacutter

import android.app.Application
import android.os.StrictMode
import com.mediacutter.data.CrashHandler
import com.mediacutter.data.Messages
import com.mediacutter.data.Settings
import com.mediacutter.data.fs.Drafts
import com.mediacutter.data.fs.JsonDrafts
import com.mediacutter.data.fs.Paths
import com.mediacutter.data.fs.Trash
import com.mediacutter.data.meta.MetaStore
import com.mediacutter.data.save.Combines
import com.mediacutter.data.save.Saves
import com.mediacutter.ui.AppState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/** Manual dependency container, as in Media Viewer. */
class MediaCutterApp : Application() {
    /** Saves run here, so leaving the editor doesn't stop them (todo §13.1). */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val meta by lazy { MetaStore(File(filesDir, "frames")) }
    val drafts: Drafts by lazy { JsonDrafts(File(filesDir, "drafts")) }
    val settings by lazy { Settings(this) }
    val messages = Messages()
    val state by lazy { AppState(this) }

    /** Purges leftovers from disk on creation: first touch it off the main thread. */
    val trash by lazy { Trash(this) }
    val saves by lazy { Saves(this, appScope, messages, trash) }
    val combines by lazy { Combines(this, appScope, messages, saves) }

    override fun onCreate() {
        super.onCreate()
        // The crash screen's own process needs nothing else.
        if (CrashHandler.isCrashProcess(this)) return
        CrashHandler.install(this)
        val started = System.currentTimeMillis()
        appScope.launch(Dispatchers.IO) {
            trash
            saves.purgeLeftoverParts()
            meta.prune()
            // Copies of files without a path left by an editor the app was killed in.
            Paths.copiesDir(this@MediaCutterApp).listFiles()?.forEach { if (it.lastModified() < started) it.deleteRecursively() }
        }
        if (BuildConfig.DEBUG) {
            // No main-thread disk I/O (Media Viewer README §8).
            StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().penaltyLog().build())
        }
    }
}
