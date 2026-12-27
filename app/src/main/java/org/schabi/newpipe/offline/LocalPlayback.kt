// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.offline

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import com.google.android.exoplayer2.source.MediaSource
import com.google.android.exoplayer2.source.ProgressiveMediaSource
import com.google.android.exoplayer2.upstream.ContentDataSource
import com.google.android.exoplayer2.upstream.FileDataSource
import io.reactivex.rxjava3.core.Single
import java.io.FileNotFoundException
import org.schabi.newpipe.App
import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream
import org.schabi.newpipe.player.mediaitem.StreamInfoTag
import us.shandian.giga.get.sqlite.FinishedMissionStore

object LocalPlayback {
    private fun imports(context: Context) = context.getSharedPreferences("local_videos", Context.MODE_PRIVATE)

    fun remember(context: Context, uri: Uri) {
        require(uri.scheme == "content")
        context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        imports(context).edit().putBoolean(uri.toString(), true).apply()
    }

    internal fun index(context: Context): OfflineIndex {
        val videos = mutableListOf<LocalVideo>()
        FinishedMissionStore(context).use { store ->
            store.videoLocations().use {
                while (it.moveToNext()) videos.add(LocalVideo(it.getString(0), it.getString(1)))
            }
        }
        imports(context).all.keys.forEach { videos.add(LocalVideo(it)) }
        return OfflineIndex(videos)
    }

    internal fun title(context: Context, uri: Uri): String {
        val column = OpenableColumns.DISPLAY_NAME
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(column), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull()
        return name ?: uri.lastPathSegment?.substringAfterLast('/') ?: context.getString(R.string.offline_videos)
    }

    @JvmStatic
    fun info(service: Int, key: String): Single<StreamInfo> = Single.fromCallable {
        val context = App.instance
        index(context).resolve(key) { video ->
            val uri = Uri.parse(video.location)
            runCatching {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
                    if (descriptor.length == 0L) return@use null
                    val reader = MediaMetadataRetriever()
                    val seconds = try {
                        if (descriptor.declaredLength < 0) {
                            reader.setDataSource(descriptor.fileDescriptor)
                        } else {
                            reader.setDataSource(descriptor.fileDescriptor, descriptor.startOffset, descriptor.declaredLength)
                        }
                        reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.div(1000)
                    } catch (_: RuntimeException) {
                        null // ExoPlayer can still handle formats the system retriever does not understand.
                    } finally {
                        reader.release()
                    }
                    LocalInfo(service, key, title(context, uri), video.location, seconds ?: -1L)
                }
            }.getOrNull()
        } ?: throw FileNotFoundException(context.getString(R.string.offline_missing))
    }

    // Keep the playlist key for Room history. Only the URI from the local index can reach ExoPlayer.
    private class LocalInfo(service: Int, key: String, title: String, val location: String, seconds: Long) :
        StreamInfo(service, key, key, StreamType.VIDEO_STREAM, key, title, 0) {
        init {
            duration = seconds
            uploaderName = App.instance.getString(R.string.offline_videos)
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
