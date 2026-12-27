package com.mediacutter

import android.app.AppOpsManager
import android.net.Uri
import android.os.Process
import android.os.Looper
import com.github.takahirom.roborazzi.captureRoboImage
import com.mediacutter.domain.FramePos
import com.mediacutter.ui.Screen
import com.mediacutter.ui.cut.CutEditor
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowEnvironment
import java.io.File
import java.time.Duration

/** The README screenshots (tools/readme-screenshots.sh), from the real activity with the test animations it makes. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ReadmeScreenshots {
    private val media = File(System.getProperty("readme.media") ?: "build/readme-media")
    private val images = File(System.getProperty("readme.images") ?: "build/readme-images")

    @Before
    fun access() {
        // Environment.isExternalStorageManager() needs an external storage dir, then reads this app op (its OPSTR_ constant is a hidden system API).
        ShadowEnvironment.addExternalDir(media.path)
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context.getSystemService(AppOpsManager::class.java)).setMode(
            "android:manage_external_storage", Process.myUid(), context.packageName, AppOpsManager.MODE_ALLOWED,
        )
    }

    // Background work (frame tables, analysis, thumbnails) runs on real threads; its results are posted to the paused main looper.
    private fun settle(timeoutMs: Long = 60_000, done: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!done()) {
            assertTrue("timed out", System.currentTimeMillis() < end)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.sleep(50)
        }
        repeat(20) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.sleep(50)
        }
    }

    private fun openEditor(): Pair<MainActivity, CutEditor> {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val app = activity.application as MediaCutterApp
        app.state.open(File(media, "scenes.gif").path)
        settle { app.state.screen is Screen.Editing }
        val editor = (app.state.screen as Screen.Editing).editor
        editor.findScenes()
        settle { editor.tables.all { it.complete } && !editor.analysing }
        return activity to editor
    }

    private fun editorShot(name: String) {
        val (activity, editor) = openEditor()
        if (editor.cut.size > 3) {
            editor.setRemoved(listOf(2), true)
            editor.select(1)
        }
        editor.seek(editor.cut[1].let { FramePos(it.source, it.first + 5) }, 1)
        settle { true }
        activity.window.decorView.captureRoboImage(File(images, name).path)
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    fun editorPhone() = editorShot("editor-phone.png")

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-xhdpi")
    fun editorTablet() = editorShot("editor-tablet.png")

    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    fun combine() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val app = activity.application as MediaCutterApp
        app.state.combine(listOf(Uri.fromFile(File(media, "left.gif")), Uri.fromFile(File(media, "right.gif"))))
        settle { (app.state.screen as? Screen.Combining)?.session?.let { it.analysis != null || it.failed != null } == true }
        activity.window.decorView.captureRoboImage(File(images, "combine.png").path)
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    fun settings() {
        val (activity, _) = openEditor()
        (activity.application as MediaCutterApp).state.settingsOpen = true
        settle { true }
        activity.window.decorView.captureRoboImage(File(images, "settings.png").path)
    }
}
