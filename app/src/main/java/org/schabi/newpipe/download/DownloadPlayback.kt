// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.download

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.ConnectivityManager
import android.net.Uri
import androidx.annotation.StringRes
import com.google.android.exoplayer2.source.MediaSource
import com.google.android.exoplayer2.source.ProgressiveMediaSource
import com.google.android.exoplayer2.upstream.ContentDataSource
import com.google.android.exoplayer2.upstream.FileDataSource
import io.reactivex.rxjava3.core.Single
import java.io.IOException
import org.schabi.newpipe.App
import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream
import org.schabi.newpipe.player.mediaitem.StreamInfoTag
import org.schabi.newpipe.util.ExtractorHelper

object DownloadPlayback {
    class Unavailable(@StringRes val reason: Int, cause: Throwable? = null) : IOException(App.instance.getString(reason), cause)

    @JvmStatic
    fun stream(service: Int, url: String, title: String?, forceLoad: Boolean): Single<StreamInfo> = Single.defer {
        val local = LocalDownloads(App.instance).find(service, url, title)
        if (local != null) return@defer Single.just<StreamInfo>(local)

        val network = App.instance.getSystemService(ConnectivityManager::class.java)
        if (network?.activeNetwork == null) {
            Single.error<StreamInfo>(Unavailable(R.string.local_offline))
        } else {
            ExtractorHelper.getStreamInfo(service, url, forceLoad)
        }
    }

    internal fun inspect(context: Context, service: Int, url: String, title: String, uri: Uri, audioDownload: Boolean, requireTracks: Boolean = false): LocalInfo {
        var audio = false
        var video = false
        var seconds = -1L
        val reader = MediaExtractor()
        try {
            reader.setDataSource(context, uri, null)
            for (index in 0 until reader.trackCount) {
                val format = reader.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) video = true
                if (mime.startsWith("audio/")) audio = true
                if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    seconds = maxOf(seconds, format.getLong(MediaFormat.KEY_DURATION) / 1000000)
                }
            }
        } catch (_: IOException) {
            // Android's extractor can lack a demuxer that the in-app ExoPlayer supports.
        } finally {
            reader.release()
        }
        // Check whether the same URI that the player will open is actually readable.
        // MediaExtractor may open a URI via a provider-specific alternate path.
        val first = context.contentResolver.openInputStream(uri)?.use { it.read() }
        if (first == null || first < 0) throw IOException("Empty download")
        if (!audio && !video && first == 'O'.code) {
            // Some older Android extractors cannot read Ogg Opus. Check the
            // identification packet before handing it to the built-in player.
            context.contentResolver.openInputStream(uri)?.buffered()?.use { input ->
                val header = ByteArray(64)
                if (input.read(header) == header.size) {
                    val data = String(header, Charsets.ISO_8859_1)
                    audio = data.startsWith("OggS") && data.indexOf("OpusHead") == 28
                }
            }
        }
        if (!audio && !video && requireTracks) throw IOException("No media tracks")
        if (!audio && !video) {
            val suffix = uri.lastPathSegment.orEmpty().substringAfterLast('.').lowercase()
            video = !audioDownload && suffix !in setOf("m4a", "opus", "ogg", "mp3", "weba", "aac", "flac", "wav", "m4b") &&
                context.contentResolver.getType(uri)?.startsWith("audio/") != true
        }
        return LocalInfo(service, url, title, uri.toString(), seconds, video)
    }

    @JvmStatic
    fun isLocal(info: StreamInfo?): Boolean = info is LocalInfo

    @JvmStatic
    fun isLocalAudio(info: StreamInfo?): Boolean = info is LocalInfo && info.streamType == StreamType.AUDIO_STREAM

    @JvmStatic
    fun playbackUri(info: StreamInfo): String = (info as? LocalInfo)?.location ?: info.url

    internal class LocalInfo(service: Int, key: String, title: String, val location: String, seconds: Long, video: Boolean) :
        StreamInfo(
            service,
            key,
            key,
            if (video) StreamType.VIDEO_STREAM else StreamType.AUDIO_STREAM,
            key,
            title,
            org.schabi.newpipe.extractor.stream.StreamExtractor.NO_AGE_LIMIT
        ) {
        init {
            duration = seconds
            uploaderName = App.instance.getString(if (video) R.string.local_playing_video else R.string.local_playing_audio)
            if (video) {
                videoStreams = listOf(
                    VideoStream.Builder().setId(location).setContent(location, true)
                        .setIsVideoOnly(false).setResolution("").build()
                )
            } else {
                audioStreams = listOf(AudioStream.Builder().setId(location).setContent(location, true).setAverageBitrate(-1).build())
            }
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
        return factory.createMediaSource(StreamInfoTag.of(info).asMediaItem())
    }
}
