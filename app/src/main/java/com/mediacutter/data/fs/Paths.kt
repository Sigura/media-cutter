package com.mediacutter.data.fs

import android.content.ContentUris
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException


/**
 * File paths for URIs handed to the app (todo §13.1): the cut is saved next to its source, so the
 * editor works on paths, with all-files access as in Media Viewer. Knows `file://`, Media Viewer's
 * FileProvider (`root-path`), the external storage, media and downloads documents providers and
 * MediaStore. A file with no path, or one this app can't read, is copied to the cache ([copyToCache]). Blocking.
 */
object Paths {
    private const val MEDIA_VIEWER_FILES = "com.mediaviewer.files"

    fun fromUri(context: Context, uri: Uri): String? = pathOf(context, uri)?.takeIf { File(it).canRead() }

    /**
     * The path behind [uri], readable or not. Without all-files access the path may exist but be closed to this
     * app, while the URI's read grant still works: [fromUri] then gives null, so the file is read through the URI
     * ([copyToCache]) unless access is asked for first.
     */
    fun pathOf(context: Context, uri: Uri): String? {
        when (uri.scheme) {
            "file" -> return uri.path
            "content" -> {}
            else -> return null
        }
        val authority = uri.authority ?: return null
        // Media Viewer shares files as content://com.mediaviewer.files/root/<absolute path>.
        if (authority == MEDIA_VIEWER_FILES || authority.endsWith(".files")) {
            val segs = uri.pathSegments
            if (segs.size > 1 && segs[0] == "root") return "/" + segs.drop(1).joinToString("/")
        }
        val docId = if (DocumentsContract.isDocumentUri(context, uri)) DocumentsContract.getDocumentId(uri) else null
        if (authority == "com.android.providers.media.documents" && docId != null) {
            val media = if (Build.VERSION.SDK_INT >= 29) {
                try {
                    MediaStore.getMediaUri(context, uri)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "No media URI for $uri", e)
                    null
                }
            } else {
                null
            }
            return (media ?: mediaStoreUri(docId))?.let { dataColumn(context, it) }
        }
        if (authority == "com.android.providers.downloads.documents" && docId != null) {
            val rest = docId.substringAfter(':', "")
            return when {
                docId.startsWith("raw:") -> rest.takeIf { File(it).isFile }
                docId.startsWith("msf:") -> rest.toLongOrNull()?.let { dataColumn(context, ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), it)) }
                else -> docId.toLongOrNull()?.let { dataColumn(context, ContentUris.withAppendedId(Uri.parse("content://downloads/public_downloads"), it)) }
            } ?: dataColumn(context, uri)
        }
        if (authority == "com.android.externalstorage.documents") {
            val id = docId ?: return null
            val volume = id.substringBefore(':')
            val rel = id.substringAfter(':', "")
            val root = if (volume.equals("primary", ignoreCase = true)) {
                Environment.getExternalStorageDirectory().path
            } else {
                "/storage/$volume"
            }
            return if (rel.isEmpty()) root else "$root/$rel"
        }
        return dataColumn(context, uri)
    }

    /** The MediaStore item of a media documents id such as `video:123`. */
    private fun mediaStoreUri(docId: String): Uri? {
        val id = docId.substringAfter(':', "").toLongOrNull() ?: return null
        val base = when (docId.substringBefore(':')) {
            "video" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            "image" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            "document" -> MediaStore.Files.getContentUri("external")
            else -> return null
        }
        return ContentUris.withAppendedId(base, id)
    }

    /** Where a cut of a file without a path is saved: `Movies/MediaCutter` or `Pictures/MediaCutter`. */
    fun publicDir(video: Boolean): File = File(
        Environment.getExternalStoragePublicDirectory(if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES),
        "MediaCutter",
    )

    /** Copies of files without a path, one folder per copy so the copy keeps its name. */
    fun copiesDir(context: Context): File = File(context.cacheDir, "opened")

    /**
     * Copies [uri] into [copiesDir] under its display name, for a file the app can't reach by path.
     * Blocking; [isCancelled] is checked between chunks and throws [InterruptedException]. Returns
     * the copy; a failed or cancelled copy is deleted.
     */
    fun copyToCache(context: Context, uri: Uri, isCancelled: () -> Boolean, progress: (Float) -> Unit): File {
        val r = context.contentResolver
        val (name, size) = nameAndSize(context, uri)
        val safe = name?.replace('/', '_')?.takeIf { it.isNotBlank() && it != "." && it != ".." }
            ?: ("file." + (MimeTypeMap.getSingleton().getExtensionFromMimeType(r.getType(uri)) ?: "bin"))
        val dir = File(copiesDir(context), System.nanoTime().toString())
        if (!dir.mkdirs()) throw IOException("Can't create ${dir.path}")
        val out = File(dir, safe)
        try {
            val input = r.openInputStream(uri) ?: throw IOException("The other app gave no data")
            input.use { ins ->
                out.outputStream().use { os ->
                    val buf = ByteArray(1 shl 20)
                    var done = 0L
                    while (true) {
                        if (isCancelled()) throw InterruptedException()
                        val n = ins.read(buf)
                        if (n < 0) break
                        os.write(buf, 0, n)
                        done += n
                        if (size > 0) progress((done.toFloat() / size).coerceIn(0f, 1f))
                    }
                }
            }
            return out
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw e
        }
    }

    /** The display name and size (-1 when unknown) a provider gives for [uri]. Blocking. */
    fun nameAndSize(context: Context, uri: Uri): Pair<String?, Long> {
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) return (if (c.isNull(0)) null else c.getString(0)) to (if (c.isNull(1)) -1L else c.getLong(1))
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "No name for $uri", e)
        }
        return null to -1L
    }

    /**
     * Tells MediaStore about new, moved or deleted files, so galleries see the change. Returns each
     * path's content URI (null for a path that no longer exists or wasn't indexed).
     */
    suspend fun scan(context: Context, vararg paths: String): List<Uri?> {
        val distinct = paths.distinct()
        if (distinct.isEmpty()) return emptyList()
        val uris = HashMap<String, Uri?>()
        val all = CompletableDeferred<Unit>()
        MediaScannerConnection.scanFile(context.applicationContext, distinct.toTypedArray(), null) { path, uri ->
            synchronized(uris) {
                uris[path] = uri
                if (uris.size == distinct.size) all.complete(Unit)
            }
        }
        // A scan normally takes well under a second; don't hold a save's result on a stuck one.
        withTimeoutOrNull(10_000) { all.await() } ?: Log.w(TAG, "Media scan of ${paths.joinToString()} didn't finish")
        return synchronized(uris) { paths.map { uris[it] } }
    }

    /** Deletes a copy made by [copyToCache] (its folder too). Blocking. */
    fun deleteCopy(context: Context, file: File) {
        val dir = file.parentFile ?: return
        if (dir.parentFile == copiesDir(context)) dir.deleteRecursively()
    }

    /** MediaStore and providers that still fill the `_data` column. */
    @Suppress("DEPRECATION")
    private fun dataColumn(context: Context, uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.takeIf { File(it).isFile } else null
        }
    } catch (e: SecurityException) {
        Log.w(TAG, "No path for $uri", e)
        null
    } catch (e: IllegalArgumentException) {
        Log.w(TAG, "No path for $uri", e)
        null
    }
}
