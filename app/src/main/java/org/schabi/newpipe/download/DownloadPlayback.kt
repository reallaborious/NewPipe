// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.download

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import com.google.android.exoplayer2.source.MediaSource
import com.google.android.exoplayer2.source.ProgressiveMediaSource
import com.google.android.exoplayer2.upstream.ContentDataSource
import com.google.android.exoplayer2.upstream.FileDataSource
import io.reactivex.rxjava3.core.Single
import org.schabi.newpipe.App
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream
import org.schabi.newpipe.player.mediaitem.StreamInfoTag
import org.schabi.newpipe.util.ExtractorHelper
import us.shandian.giga.get.sqlite.FinishedMissionStore

object DownloadPlayback {
    @JvmStatic
    fun stream(service: Int, url: String, title: String?, forceLoad: Boolean): Single<StreamInfo> = Single.defer {
        val local = try {
            find(App.instance, service, url, title)
        } catch (error: Exception) {
            Log.w("DownloadPlayback", "Could not query downloads", error)
            null
        }
        if (local == null) ExtractorHelper.getStreamInfo(service, url, forceLoad) else Single.just<StreamInfo>(local)
    }

    private val validId = Regex("[a-zA-Z0-9_-]{11}")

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
        return id?.takeIf { validId.matches(it) }
    }

    private fun find(context: Context, service: Int, url: String, title: String?): LocalInfo? {
        if (url.isBlank()) return null
        val id = youtubeId(url)
        val store = FinishedMissionStore(context)
        try {
            store.completedVideos().use { rows ->
                while (rows.moveToNext()) {
                    val source = rows.getString(0)
                    if (source != url && (id == null || youtubeId(source) != id)) continue
                    val uri = Uri.parse(rows.getString(1))
                    if (uri.scheme != "file" && uri.scheme != "content") continue
                    val seconds = try {
                        duration(context, uri)
                    } catch (error: Exception) {
                        Log.d("DownloadPlayback", "Skipped unavailable file: " + error.javaClass.simpleName)
                        null
                    } ?: continue
                    val name = title?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: url
                    return LocalInfo(service, url, name, uri.toString(), seconds)
                }
            }
        } finally {
            store.close()
        }
        return null
    }

    private fun duration(context: Context, uri: Uri): Long? {
        val reader = MediaExtractor()
        try {
            reader.setDataSource(context, uri, null)
            for (index in 0 until reader.trackCount) {
                val format = reader.getTrackFormat(index)
                if (format.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
                    return if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) / 1000000 else -1L
                }
            }
        } finally {
            reader.release()
        }
        return null
    }

    @JvmStatic
    fun isLocal(info: StreamInfo?): Boolean = info is LocalInfo

    // Keep the playlist key for Room history. Only the URI from the local index can reach ExoPlayer.
    private class LocalInfo(service: Int, key: String, title: String, val location: String, seconds: Long) :
        StreamInfo(service, key, key, StreamType.VIDEO_STREAM, key, title, org.schabi.newpipe.extractor.stream.StreamExtractor.NO_AGE_LIMIT) {
        init {
            duration = seconds
            uploaderName = App.instance.getString(org.schabi.newpipe.R.string.downloads_title)
            videoStreams = listOf(
                VideoStream.Builder().setId(location).setContent(location, true)
                    .setIsVideoOnly(false).setResolution("").build()
            )
        }
    }

    @JvmStatic
    fun source(context: Context, info: StreamInfo): MediaSource {
        require(info is LocalInfo)
        val uri = Uri.parse(info.location)
        val factory = when (uri.scheme) {
            "content" -> ProgressiveMediaSource.Factory { ContentDataSource(context) }
            "file" -> ProgressiveMediaSource.Factory { FileDataSource() }
            else -> error("Unsupported local URI")
        }
        val item = StreamInfoTag.of(info).asMediaItem().buildUpon().setUri(uri).build()
        return factory.createMediaSource(item)
    }
}
