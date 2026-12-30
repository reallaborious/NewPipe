// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.download

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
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

    private fun localUri(path: String): Uri? {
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

    private fun matches(folder: Uri, names: Set<String>): Map<String, Uri> {
        if (folder.scheme == "file") {
            val dir = File(requireNotNull(folder.path))
            return names.map { File(dir, it) }.filter { it.isFile }.associate { it.name to Uri.fromFile(it) }
        }
        val docs = DocumentsContract.buildChildDocumentsUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_DOCUMENT_ID)
        val files = mutableMapOf<String, Uri>()
        context.contentResolver.query(docs, columns, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(0)
                if (name in names) {
                    files[name] = DocumentsContract.buildDocumentUriUsingTree(folder, cursor.getString(1))
                }
            }
        } ?: throw IOException("Cannot read downloads directory")
        return files
    }

    private fun stem(title: String) = FilenameUtils.createFilename(context, title).trim()

    fun find(service: Int, url: String, title: String?, required: Boolean): DownloadPlayback.LocalInfo? {
        val direct = localUri(url)
        val id = youtubeId(url)
        fun same(source: String) = source == url || (id != null && youtubeId(source) == id)
        val candidates = linkedSetOf<Uri>()
        val claimed = hashSetOf<Uri>()
        var failure: Exception? = null
        if (direct != null) {
            candidates.add(direct)
        } else {
            val store = FinishedMissionStore(context)
            try {
                store.completedMedia().use { rows ->
                    while (rows.moveToNext()) {
                        val uri = localUri(rows.getString(1)) ?: continue
                        if (claimed.add(uri) && same(rows.getString(0))) candidates.add(uri)
                    }
                }
            } finally {
                store.close()
            }
        }
        val label = title?.takeIf { it.isNotBlank() && it != url }
            ?: streams.getStream(service.toLong(), url).blockingFirst().firstOrNull()?.title
        fun inspect(uri: Uri): DownloadPlayback.LocalInfo? = try {
            DownloadPlayback.inspect(context, service, url, label ?: uri.lastPathSegment ?: url, uri)
        } catch (error: Exception) {
            failure = error
            null
        }
        for (uri in candidates) {
            inspect(uri)?.let { return it }
        }
        if (direct == null) {
            val base = label?.let { stem(it) }?.takeIf { it.isNotBlank() && '/' !in it }
            val identified = listOfNotNull(id, if (base != null && id != null) "$base [$id]" else null)
            val names = (identified + listOfNotNull(base)).flatMap { name -> extensions.map { "$name.$it" } }.toSet()
            val folders = listOfNotNull(
                folder(R.string.download_path_video_key, Environment.DIRECTORY_MOVIES),
                folder(R.string.download_path_audio_key, Environment.DIRECTORY_MUSIC)
            )
            val found = mutableListOf<Map<String, Uri>>()
            for (folder in folders.distinct()) {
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
                            throw IOException(context.getString(R.string.local_ambiguous))
                        }
                        inspect(uri)?.let { return it }
                    }
                }
            }
        }
        if (required || failure != null || candidates.isNotEmpty()) {
            throw IOException(context.getString(R.string.local_video_error), failure)
        }
        return null
    }
}
