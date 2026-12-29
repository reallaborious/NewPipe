// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.download

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.widget.TextView
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.MainActivity
import org.schabi.newpipe.NewPipeDatabase
import org.schabi.newpipe.R
import org.schabi.newpipe.database.stream.model.StreamEntity
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream
import org.schabi.newpipe.local.playlist.LocalPlaylistManager
import org.schabi.newpipe.player.helper.PlayerHolder
import org.schabi.newpipe.settings.tabs.Tab
import org.schabi.newpipe.settings.tabs.TabsManager
import org.schabi.newpipe.util.FilenameUtils
import org.schabi.newpipe.util.InfoCache
import org.schabi.newpipe.util.NavigationHelper
import us.shandian.giga.get.sqlite.FinishedMissionStore

/** Run on a disposable API 28 emulator. Exercises the actual row listener and player service. */
class PlaylistMediaTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)
    private val holder = PlayerHolder.getInstance()

    private fun copy(asset: String, file: File): File {
        instrumentation.context.assets.open(asset).use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        return file
    }

    private fun await(description: String, check: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 25000
        while (SystemClock.elapsedRealtime() < deadline) {
            var done = false
            instrumentation.runOnMainSync { done = check() }
            if (done) return
            SystemClock.sleep(100)
        }
        throw AssertionError(description)
    }

    private fun shell(command: String) {
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
    }

    private fun offline() {
        shell("cmd connectivity airplane-mode enable")
        shell("svc wifi disable")
        shell("svc data disable")
        val network = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        await("Airplane mode or network state incorrect") {
            Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1 && network.activeNetwork == null
        }
    }

    private fun row(id: String, title: String) = StreamEntity(
        serviceId = 0,
        url = "https://www.youtube.com/watch?v=$id",
        title = title,
        streamType = StreamType.VIDEO_STREAM,
        duration = 12,
        uploader = "Original uploader"
    )

    @Test
    fun airplaneBeforeTap() = playlist(false)

    @Test
    fun airplaneDuringPlayback() = playlist(true)

    private fun playlist(disconnect: Boolean) {
        val stamp = if (disconnect) "during" else "before"
        val folder = File(android.os.Environment.getExternalStorageDirectory(), "Music/NewPipe")
        folder.mkdirs()
        val title = "Audio $stamp? #1"
        val audio = copy("tone.m4a", File(folder, FilenameUtils.createFilename(context, title) + ".m4a"))
        val video = copy("offline.mp4", File(context.cacheDir, "renamed $stamp.mp4"))
        val rows = listOf(row("first123456", "First"), row("music123456", title), row("video123456", "Next"))
        val manager = LocalPlaylistManager(NewPipeDatabase.getInstance(context))
        manager.createPlaylist(stamp, rows).blockingGet()
        val uid = manager.getPlaylists().blockingFirst().single { it.orderingName == stamp }.uid
        val store = FinishedMissionStore(context)
        prefs.edit().putString(context.getString(R.string.autoplay_key), context.getString(R.string.autoplay_never_key))
            .putString(context.getString(R.string.download_path_audio_key), folder.toURI().toString()).apply()
        try {
            store.writableDatabase.execSQL(
                "INSERT INTO finished_missions(path,url,bytes_downloaded,timestamp,kind) VALUES (?,?,?,?,?)",
                arrayOf<Any>(video.path, "https://youtu.be/video123456?t=1", video.length(), 10L, "v")
            )
            store.writableDatabase.execSQL(
                "INSERT INTO finished_missions(path,url,bytes_downloaded,timestamp,kind) VALUES (?,?,?,?,?)",
                arrayOf<Any>(Uri.fromFile(video).toString() + ".missing", rows.first().url, 0L, 11L, "v")
            )
            if (disconnect) {
                val network = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                await("Network unavailable before tap") { network.activeNetwork != null }
            } else {
                offline()
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                scenario.onActivity {
                    activity = it
                    NavigationHelper.openLocalPlaylistFragment(it.supportFragmentManager, uid, stamp)
                }
                await("Playlist row not found") {
                    val views = ArrayList<View>()
                    activity.window.decorView.findViewsWithText(views, title, View.FIND_VIEWS_WITH_TEXT)
                    var target: View? = views.filterIsInstance<TextView>().firstOrNull { it.isShown && it.text.toString() == title }
                    while (target != null && !target.isClickable) target = target.parent as? View
                    target?.performClick() == true
                }
                fun playing(file: File, index: Int, position: Long): Boolean {
                    val player = holder.player.orElse(null) ?: return false
                    val engine = player.exoPlayer ?: return false
                    val media = engine.currentMediaItem ?: return false
                    val queue = player.playQueue ?: return false
                    if (!engine.isPlaying || queue.index != index || engine.currentPosition < position) return false
                    if (engine.currentMediaItemIndex != index || media.localConfiguration?.uri != Uri.fromFile(file)) return false
                    assertEquals(Uri.fromFile(file), media.requestMetadata.mediaUri)
                    assertEquals(rows.map { it.url }, queue.streams.map { it.url })
                    return if (index == 1) {
                        engine.videoFormat == null && (engine.audioDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
                    } else {
                        (engine.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
                    }
                }
                await("No local audio decoder output at index 1") { playing(audio, 1, 300) }
                if (disconnect) offline()
                await("Audio did not continue in airplane mode") { playing(audio, 1, 4000) }
                await("No automatic transition to local video at index 2") { playing(video, 2, 200) }
                scenario.onActivity { holder.stopService() }
            }
        } finally {
            store.writableDatabase.delete("finished_missions", "timestamp IN (10,11)", null)
            store.close()
            audio.delete()
            video.delete()
        }
    }

    @Test
    fun downloadsRowPlaysAudioInternally() {
        val audio = copy("tone.m4a", File(context.cacheDir, "local audio.m4a"))
        val store = FinishedMissionStore(context)
        val monitor = instrumentation.addMonitor(LocalVideoActivity::class.java.name, null, false)
        try {
            store.writableDatabase.execSQL(
                "INSERT INTO finished_missions(path,url,bytes_downloaded,timestamp,kind) VALUES (?,?,?,?,?)",
                arrayOf<Any>(Uri.fromFile(audio).toString(), "https://youtu.be/sound123456", audio.length(), 30L, "a")
            )
            ActivityScenario.launch(DownloadActivity::class.java).use { scenario ->
                lateinit var activity: DownloadActivity
                scenario.onActivity { activity = it }
                await("Downloads row missing") {
                    val views = ArrayList<View>()
                    activity.window.decorView.findViewsWithText(views, audio.name, View.FIND_VIEWS_WITH_TEXT)
                    var target = views.firstOrNull { it.isShown }
                    while (target != null && !target.isClickable) target = target.parent as? View
                    target?.performClick() == true
                }
                val viewer = instrumentation.waitForMonitorWithTimeout(monitor, 10000) ?: error("Internal player didn't open")
                try {
                    await("No sound in Downloads player") {
                        val root = viewer.findViewById<android.view.ViewGroup>(android.R.id.content)
                        val surface = root.getChildAt(0) as com.google.android.exoplayer2.ui.PlayerView
                        val engine = surface.player as? com.google.android.exoplayer2.ExoPlayer ?: return@await false
                        engine.isPlaying && engine.currentMediaItem?.localConfiguration?.uri == Uri.fromFile(audio) &&
                            (engine.audioDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
                    }
                } finally {
                    instrumentation.runOnMainSync { viewer.finish() }
                }
            }
        } finally {
            instrumentation.removeMonitor(monitor)
            store.writableDatabase.delete("finished_missions", "timestamp = 30", null)
            store.close()
            audio.delete()
        }
    }

    @Test
    fun audioMissionAndCollision() {
        val audio = copy("tone.m4a", File(context.cacheDir, "collision.m4a"))
        val store = FinishedMissionStore(context)
        prefs.edit().putString(context.getString(R.string.download_path_audio_key), audio.parent).apply()
        val first = row("audio123456", "Renamed")
        val second = row("other123456", "collision")
        val cache = InfoCache.getInstance()
        val remote = object : StreamInfo(0, second.url, second.url, StreamType.VIDEO_STREAM, "other123456", second.title, 0) {}
        cache.putInfo(0, second.url, remote, InfoCache.Type.STREAM)
        try {
            store.writableDatabase.execSQL(
                "INSERT INTO finished_missions(path,url,bytes_downloaded,timestamp,kind) VALUES (?,?,?,?,?)",
                arrayOf<Any>(Uri.fromFile(audio).toString(), "https://youtu.be/audio123456", audio.length(), 20L, "a")
            )
            val local = DownloadPlayback.stream(0, first.url, first.title, true).blockingGet()
            assertEquals(StreamType.AUDIO_STREAM, local.streamType)
            assertTrue(local.videoStreams.isEmpty())
            assertEquals(Uri.fromFile(audio).toString(), local.audioStreams.single().content)
            assertTrue(remote === DownloadPlayback.stream(0, second.url, second.title, false).blockingGet())
            assertTrue(audio.delete())
            DownloadPlayback.stream(0, first.url, first.title, false).test().assertError(IOException::class.java)
        } finally {
            cache.removeInfo(0, second.url, InfoCache.Type.STREAM)
            store.writableDatabase.delete("finished_missions", "timestamp = 20", null)
            store.close()
            audio.delete()
        }
    }

    @Test
    fun playAudioOnlyOnOnlineItem() {
        // The online path receives a cached extractor result with fixture bytes and an unusable video URL.
        val file = copy("tone.m4a", File(context.cacheDir, "server.m4a"))
        val url = "https://soundcloud.com/test/online-track"
        val info = object : StreamInfo(1, url, url, StreamType.VIDEO_STREAM, "online", "Online test", 0) {
            init {
                duration = 12
                uploaderName = "Test"
                audioStreams = listOf(
                    AudioStream.Builder().setId("audio").setContent(Uri.fromFile(file).toString(), true)
                        .setMediaFormat(MediaFormat.M4A).setAverageBitrate(32).build()
                )
                videoStreams = listOf(
                    VideoStream.Builder().setId("video").setContent("https://invalid.invalid/video.mp4", true)
                        .setMediaFormat(MediaFormat.MPEG_4).setIsVideoOnly(false).setResolution("360p").build()
                )
            }
        }
        val cache = InfoCache.getInstance()
        // A failed kiosk or comments request clears InfoCache. Isolate the test from both.
        TabsManager.getManager(context).saveTabs(listOf(Tab.BlankTab()))
        prefs.edit().putBoolean(context.getString(R.string.show_comments_key), false)
            .putString(context.getString(R.string.autoplay_key), context.getString(R.string.autoplay_never_key)).apply()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                scenario.onActivity {
                    activity = it
                    cache.putInfo(1, url, info, InfoCache.Type.STREAM)
                    NavigationHelper.openVideoDetailFragment(it, it.supportFragmentManager, 1, url, info.name, null, false)
                }
                await("Play audio only missing") {
                    val button = activity.findViewById<TextView>(R.id.detail_controls_background)
                    if (button == null || !button.isShown || !button.isEnabled) return@await false
                    assertEquals("Play audio only", button.text.toString())
                    assertTrue(info === cache.getFromKey(1, url, InfoCache.Type.STREAM))
                    button.performClick()
                }
                await("Built-in audio player did not decode the audio stream") {
                    val player = holder.player.orElse(null) ?: return@await false
                    val engine = player.exoPlayer ?: return@await false
                    player.audioPlayerSelected() && engine.isPlaying && engine.videoFormat == null &&
                        (engine.audioDecoderCounters?.renderedOutputBufferCount ?: 0) > 0 &&
                        player.currentStreamInfo.orElse(null) === info
                }
                scenario.onActivity { holder.stopService() }
            }
        } finally {
            file.delete()
            cache.removeInfo(1, url, InfoCache.Type.STREAM)
        }
    }
}
