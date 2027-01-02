// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.download

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import java.io.IOException
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import us.shandian.giga.get.sqlite.FinishedMissionStore
import us.shandian.giga.service.DownloadManager

/** A read-only snapshot for one automatic playlist. Run on an I/O thread. */
internal class DownloadCatalog(private val context: Context, private val manager: DownloadManager) {
    data class Snapshot(val items: List<StreamInfoItem>, val inaccessible: Boolean)

    private val downloads = LocalDownloads(context)
    private val resolver = context.contentResolver

    // A document provider and a direct file URI may refer to one physical file.
    private fun identity(uri: Uri): String {
        val stat = if (uri.scheme == "file") {
            Os.stat(requireNotNull(uri.path))
        } else {
            resolver.openFileDescriptor(uri, "r")?.use { Os.fstat(it.fileDescriptor) }
        }
        return if (stat != null && OsConstants.S_ISREG(stat.st_mode) && stat.st_ino != 0L) {
            "${stat.st_dev}:${stat.st_ino}"
        } else {
            uri.toString()
        }
    }

    private fun displayName(uri: Uri): String {
        if (uri.scheme == "content") {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) return it.getString(0)
            }
        }
        return requireNotNull(uri.lastPathSegment).substringAfterLast('/')
    }

    fun scan(audio: Boolean): Snapshot {
        val candidates = linkedMapOf<Uri, String?>()
        var inaccessible = false
        val store = FinishedMissionStore(context)
        try {
            store.completedMedia().use { rows ->
                while (rows.moveToNext()) {
                    val uri = downloads.localUri(rows.getString(1)) ?: continue
                    candidates[uri] = null
                }
            }
        } finally {
            store.close()
        }
        // Include downloads made before the catalog existed, or by an older install.
        for (dir in downloads.directories()) {
            try {
                for ((name, uri) in downloads.matches(dir).toList().sortedBy { it.first.lowercase() }) {
                    candidates[uri] = name
                }
            } catch (_: Exception) {
                inaccessible = true
            }
        }
        val pending = manager.pendingTargets().toSet()
        val seen = pending.mapTo(hashSetOf()) { runCatching { identity(it) }.getOrDefault(it.toString()) }
        val items = mutableListOf<StreamInfoItem>()
        for ((uri, label) in candidates) {
            if (Thread.currentThread().isInterrupted) throw IOException("Cancelled")
            if (uri in pending) continue
            try {
                val key = identity(uri)
                if (key in seen) continue
                val name = label ?: displayName(uri)
                val info = DownloadPlayback.inspect(
                    context,
                    ServiceList.YouTube.serviceId,
                    uri.toString(),
                    name,
                    uri,
                    audioDownload = false,
                    requireTracks = true
                )
                seen.add(key)
                if ((info.streamType == StreamType.AUDIO_STREAM) != audio) continue
                items.add(
                    StreamInfoItem(info.serviceId, info.url, name, info.streamType).apply {
                        duration = info.duration
                        uploaderName = info.uploaderName
                    }
                )
            } catch (_: Exception) {
                // Keep the catalog intact even if the card is temporarily unavailable.
                inaccessible = true
            }
        }
        return Snapshot(items, inaccessible)
    }
}
