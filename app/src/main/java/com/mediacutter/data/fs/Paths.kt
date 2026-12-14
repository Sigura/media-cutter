package com.mediacutter.data.fs

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import java.io.File

const val TAG = "MediaCutter"

/**
 * File paths for URIs handed to the app (todo §13.1): the cut is saved next to its source, so the
 * editor works on paths, with all-files access as in Media Viewer. Knows `file://`, Media Viewer's
 * FileProvider (`root-path`), the external storage documents provider and MediaStore. Blocking.
 */
object Paths {
    private const val MEDIA_VIEWER_FILES = "com.mediaviewer.files"

    fun fromUri(context: Context, uri: Uri): String? {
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
        if (authority == "com.android.externalstorage.documents") {
            val id = try {
                DocumentsContract.getDocumentId(uri)
            } catch (e: IllegalArgumentException) {
                return null
            }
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
