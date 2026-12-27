package com.mediacutter.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import com.mediacutter.data.anim.ApngAnim
import com.mediacutter.data.anim.FileSource
import com.mediacutter.data.anim.GifIndex
import com.mediacutter.data.anim.WebpAnim
import com.mediacutter.domain.FrameTable
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private class Animation(val kind: String, val width: Int, val height: Int, val table: FrameTable)

private sealed interface Loaded {
    data object Loading : Loaded
    class Ok(val anim: Animation) : Loaded
    class Failed(val message: String) : Loaded
}

// The same container checks and scans as Anim.info in :app, which can't be shared: its decoders draw with android.graphics.
private fun readAnimation(file: File): Animation {
    val head = ByteArray(4096)
    val n = RandomAccessFile(file, "r").use { it.read(head) }
    val h = head.copyOf(maxOf(n, 0))
    return when {
        n >= 6 && String(h, 0, 3, Charsets.US_ASCII) == "GIF" -> FileSource(file).use { src ->
            val g = GifIndex.scan(src)
            Animation("GIF", g.width, g.height, FrameTable.fromDelays(IntArray(g.frames.size) { g.frames[it].delayMs }))
        }
        WebpAnim.isAnimated(h) -> {
            val w = WebpAnim.scan(file) ?: error("Not an animated WebP")
            Animation("WebP", w.width, w.height, FrameTable.fromDelays(IntArray(w.frames.size) { w.frames[it].durationMs }))
        }
        ApngAnim.looksAnimated(h) -> {
            val a = FileSource(file).use { ApngAnim.scan(it) } ?: error("Not an animated PNG")
            Animation("APNG", a.width, a.height, FrameTable.fromDelays(IntArray(a.frames.size) { a.frames[it].delayMs }))
        }
        else -> error("Not an animated GIF, WebP or APNG")
    }
}

private fun secs(us: Long) = "%.3f s".format(us / 1_000_000.0)

@Composable
private fun FrameTableView(path: String?) {
    var state by remember { mutableStateOf<Loaded>(Loaded.Loading) }
    LaunchedEffect(path) {
        state = if (path == null) {
            Loaded.Failed("Usage: media-cutter <animated GIF, WebP or APNG>")
        } else {
            withContext(Dispatchers.IO) {
                try {
                    Loaded.Ok(readAnimation(File(path)))
                } catch (e: Exception) {
                    Loaded.Failed("$path: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        when (val s = state) {
            Loaded.Loading -> Text("Reading $path…")
            is Loaded.Failed -> Text(s.message, color = MaterialTheme.colorScheme.error)
            is Loaded.Ok -> {
                val t = s.anim.table
                Text(path.orEmpty(), style = MaterialTheme.typography.titleMedium)
                Text("${s.anim.kind}, ${s.anim.width} × ${s.anim.height}, ${t.count} frames, ${secs(t.endUs)}")
                LazyColumn(Modifier.padding(top = 12.dp)) {
                    item {
                        Row {
                            Text("Frame", Modifier.width(80.dp), style = MaterialTheme.typography.labelLarge)
                            Text("Starts", Modifier.width(120.dp), style = MaterialTheme.typography.labelLarge)
                            Text("Duration", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                    items(t.count) { i ->
                        Row {
                            Text("$i", Modifier.width(80.dp))
                            Text(secs(t.timeUs(i)), Modifier.width(120.dp))
                            Text(secs(t.spanUs(i, i)))
                        }
                    }
                }
            }
        }
    }
}

fun main(args: Array<String>) = application {
    Window(onCloseRequest = ::exitApplication, title = "Media Cutter") {
        MaterialTheme {
            Surface(Modifier.fillMaxSize()) {
                FrameTableView(args.firstOrNull())
            }
        }
    }
}
