// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.download

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.preference.PreferenceManager
import java.io.File
import java.io.IOException
import org.schabi.newpipe.NewPipeDatabase
import org.schabi.newpipe.R
import org.schabi.newpipe.util.FilenameUtils
import us.shandian.giga.get.sqlite.FinishedMissionStore

/** Runs on the playback I/O scheduler. Never caches a miss or opens an HTTP URI. */
internal class LocalDownloads(private val context: Context) {
    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)
    private val streams by lazy { NewPipeDatabase.getInstance(context).streamDAO() }
    private val extensions = listOf("mp4", "webm", "mkv", "3gp", "m4a", "opus", "ogg", "mp3", "weba", "aac", "flac", "wav", "m4b")

    private fun youtubeId(url: String): String? {
        val uri = Uri.parse(url)
        if (uri.scheme != "https" && uri.scheme != "http") return null
        val parts = uri.pathSegments
        val id = when (uri.host?.lowercase()) {
            "youtu.be" -> parts.firstOrNull()

            "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com" -> when (parts.firstOrNull()) {
                "watch" -> uri.getQueryParameter("v")
                "shorts", "live", "embed" -> parts.getOrNull(1)
                else -> null
            }

            else -> null
        }
        return id?.takeIf { it.matches(Regex("[a-zA-Z0-9_-]{11}")) }
    }

    fun localUri(path: String): Uri? {
        if (path.startsWith("/")) return Uri.fromFile(File(path))
        val uri = Uri.parse(path)
        return when (uri.scheme) {
            "content" -> uri
            "file" -> uri.path?.let { Uri.fromFile(File(it)) }
            else -> null
        }
    }

    private fun folder(key: Int, standard: String): Uri? {
        val value = prefs.getString(context.getString(key), null)
        if (!value.isNullOrBlank()) return localUri(value)
        if (Build.VERSION.SDK_INT > Build.VERSION_CODES.P) return null
        return Uri.fromFile(File(Environment.getExternalStorageDirectory(), "$standard/NewPipe"))
    }

    // File.exists()/isFile() collapse EACCES and ENOENT into the same false result.
    // Only an actual absence on available storage allows the online path.
    private fun present(file: File, checkedParent: Boolean = false): Boolean {
        try {
            Os.stat(file.path)
            return true
        } catch (error: ErrnoException) {
            if (error.errno != OsConstants.ENOENT) throw error
            if (checkedParent) return false
            val state = Environment.getExternalStorageState(file)
            if (state !in setOf(Environment.MEDIA_MOUNTED, Environment.MEDIA_MOUNTED_READ_ONLY, Environment.MEDIA_UNKNOWN) ||
                (state == Environment.MEDIA_UNKNOWN && (file.path.startsWith("/storage/") || file.path.startsWith("/mnt/media_rw/")))
            ) {
                throw IOException("Storage unavailable", error)
            }
            return false
        }
    }

    private fun present(uri: Uri): Boolean {
        if (uri.scheme == "file") return present(File(requireNotNull(uri.path)))
        // A null cursor, denied grant or provider failure does not prove deletion.
        val resolver = context.contentResolver
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            verifyListing(it)
            return it.moveToFirst()
        }
        // Android's ExternalStorageProvider can return null for a deleted document.
        // Check its parent only for the platform provider's known direct-child IDs.
        if (uri.authority == "com.android.externalstorage.documents" && DocumentsContract.isTreeUri(uri)) {
            val root = DocumentsContract.getTreeDocumentId(uri)
            val document = DocumentsContract.getDocumentId(uri)
            if (document.substringBeforeLast('/') == root) {
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, root)
                resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)?.use {
                    verifyListing(it)
                    while (it.moveToNext()) if (it.getString(0) == document) return true
                    return false
                }
            }
        }
        throw IOException("Cannot query download")
    }

    private fun verifyListing(cursor: android.database.Cursor) {
        val extras = cursor.extras
        if (extras.getBoolean(DocumentsContract.EXTRA_LOADING) || extras.containsKey(DocumentsContract.EXTRA_ERROR)) {
            throw IOException("Incomplete directory listing")
        }
    }

    fun matches(folder: Uri, names: Set<String>? = null): Map<String, Uri> {
        if (folder.scheme == "file") {
            val dir = File(requireNotNull(folder.path))
            if (!present(dir)) return emptyMap()
            if (names == null) {
                val entries = dir.listFiles() ?: throw IOException("Cannot list downloads")
                return entries.filter { it.isFile && supported(it.name) }.associate { it.name to Uri.fromFile(it) }
            }
            return names.map { File(dir, it) }.filter { present(it, checkedParent = true) }.associate { it.name to Uri.fromFile(it) }
        }
        val docs = DocumentsContract.buildChildDocumentsUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_DOCUMENT_ID)
        val files = mutableMapOf<String, Uri>()
        context.contentResolver.query(docs, columns, null, null, null)?.use { cursor ->
            verifyListing(cursor)
            while (cursor.moveToNext()) {
                val name = cursor.getString(0)
                if (names?.contains(name) ?: supported(name)) {
                    files[name] = DocumentsContract.buildDocumentUriUsingTree(folder, cursor.getString(1))
                }
            }
        } ?: throw IOException("Cannot read downloads directory")
        return files
    }

    private fun supported(name: String) = !name.startsWith('.') && name.substringAfterLast('.', "").lowercase() in extensions

    fun directories() = listOfNotNull(
        folder(R.string.download_path_video_key, Environment.DIRECTORY_MOVIES),
        folder(R.string.download_path_audio_key, Environment.DIRECTORY_MUSIC)
    ).distinct()

    private fun stem(title: String) = FilenameUtils.createFilename(context, title).trim()

    fun find(service: Int, url: String, title: String?): DownloadPlayback.LocalInfo? {
        val direct = localUri(url)
        val id = youtubeId(url)
        fun same(source: String) = source == url || (id != null && youtubeId(source) == id)
        val candidates = linkedMapOf<Uri, Boolean>()
        val claimed = hashSetOf<Uri>()
        var failure: Exception? = null
        if (direct != null) {
            candidates[direct] = false
        } else {
            val store = FinishedMissionStore(context)
            try {
                store.completedMedia().use { rows ->
                    while (rows.moveToNext()) {
                        val uri = localUri(rows.getString(1)) ?: continue
                        if (claimed.add(uri) && same(rows.getString(0))) {
                            candidates[uri] = rows.getString(2) == "a"
                        }
                    }
                }
            } finally {
                store.close()
            }
        }
        val label = title?.takeIf { it.isNotBlank() && it != url }
            ?: streams.getStream(service.toLong(), url).blockingFirst().firstOrNull()?.title
        fun inspect(uri: Uri, audioDownload: Boolean = false): DownloadPlayback.LocalInfo? = try {
            if (uri.scheme == "file" && !present(uri)) {
                null
            } else {
                DownloadPlayback.inspect(context, service, url, label ?: uri.lastPathSegment ?: url, uri, audioDownload)
            }
        } catch (error: Exception) {
            // Try opening first. Some providers support reading but not querying.
            if (error is SecurityException || runCatching { present(uri) }.getOrDefault(true)) failure = error
            null
        }
        for ((uri, audioDownload) in candidates) {
            inspect(uri, audioDownload)?.let { return it }
        }
        if (direct == null) {
            val base = label?.let { stem(it) }?.takeIf { it.isNotBlank() && '/' !in it }
            val identified = listOfNotNull(id, if (base != null && id != null) "$base [$id]" else null)
            val names = (identified + listOfNotNull(base)).flatMap { name -> extensions.map { "$name.$it" } }.toSet()
            val folders = directories()
            val found = mutableListOf<Map<String, Uri>>()
            for (folder in folders) {
                if (names.isEmpty()) break
                try {
                    found.add(matches(folder, names).filterValues { it !in claimed })
                } catch (error: Exception) {
                    failure = error
                }
            }
            if (found.any { it.isNotEmpty() }) {
                val ambiguous by lazy {
                    streams.downloadTitles().any { !same(it.url) && stem(it.title) == base }
                }
                // SAF document IDs can be opaque. Compare only the actual display name.
                for (name in names) {
                    for (folder in found) {
                        val uri = folder[name] ?: continue
                        if (name.substringBeforeLast('.') !in identified && ambiguous) {
                            throw DownloadPlayback.Unavailable(R.string.local_ambiguous)
                        }
                        inspect(uri)?.let { return it }
                    }
                }
            }
        }
        if (failure != null) throw DownloadPlayback.Unavailable(R.string.local_unreadable, failure)
        // A literal device URI has no corresponding online service.
        if (direct != null) throw DownloadPlayback.Unavailable(R.string.local_video_error)
        return null
    }
}
