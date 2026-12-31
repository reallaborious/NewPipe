// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.download

import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.widget.ListView
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.player.helper.PlayerHolder
import org.schabi.newpipe.streams.io.StoredFileHelper
import us.shandian.giga.get.MissionRecoveryInfo
import us.shandian.giga.get.sqlite.FinishedMissionStore
import us.shandian.giga.service.DownloadManagerService

class DownloadListsTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val context = runner.targetContext
    private val holder = PlayerHolder.getInstance()
    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)
    private val audioKey = context.getString(R.string.download_path_audio_key)
    private val videoKey = context.getString(R.string.download_path_video_key)

    private fun await(message: String, check: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 24000
        while (SystemClock.elapsedRealtime() < deadline) {
            var done = false
            runner.runOnMainSync { done = check() }
            if (done) return
            SystemClock.sleep(100)
        }
        runner.runOnMainSync {
            val player = holder.player.orElse(null)
            val engine = player?.exoPlayer
            android.util.Log.e(
                "DownloadLists",
                "Timeout $message, queue=${player?.playQueue?.streams?.map { it.url }}, state=${engine?.playbackState}, " +
                    "uri=${engine?.currentMediaItem?.localConfiguration?.uri}, audio=${engine?.audioFormat}, video=${engine?.videoFormat}",
                engine?.playerError
            )
        }
        throw AssertionError(message)
    }

    private fun open(audio: Boolean, block: (DownloadPlaylistActivity) -> Unit) {
        val monitor = runner.addMonitor(DownloadPlaylistActivity::class.java.name, null, false)
        try {
            ActivityScenario.launch(DownloadActivity::class.java).use { scenario ->
                lateinit var activity: DownloadActivity
                scenario.onActivity { activity = it }
                tapVisible("Downloads shortcut") { activity.findViewById<View>(if (audio) R.id.downloaded_audio else R.id.downloaded_videos) }
                val list = runner.waitForMonitorWithTimeout(monitor, 10000) as? DownloadPlaylistActivity ?: error("Playlist missing")
                try {
                    block(list)
                } finally {
                    runner.runOnMainSync {
                        holder.stopService()
                        if (!list.isDestroyed) list.finish()
                    }
                }
            }
        } finally {
            runner.removeMonitor(monitor)
        }
    }

    private fun expect(activity: DownloadPlaylistActivity, files: List<File>) {
        var actual = emptyList<String>()
        try {
            await("Expected ${files.map { it.name }}") {
                val list = activity.findViewById<ListView>(R.id.download_rows)
                if (list.adapter == null || !list.isEnabled) return@await false
                actual = (0 until list.count).map { list.getItemAtPosition(it).toString() }
                actual == files.map { it.name }
            }
        } finally {
            android.util.Log.i("DownloadLists", "Displayed $actual")
        }
    }

    private fun withFolder(block: (File, FinishedMissionStore) -> Unit) {
        val folder = File.createTempFile("lists", ".dir", context.cacheDir)
        check(folder.delete() && folder.mkdir())
        val oldAudio = prefs.getString(audioKey, null)
        val oldVideo = prefs.getString(videoKey, null)
        val dir = Uri.fromFile(folder).toString()
        prefs.edit().putString(audioKey, dir).putString(videoKey, dir).apply()
        val store = FinishedMissionStore(context)
        try {
            block(folder, store)
        } finally {
            store.writableDatabase.delete("finished_missions", "path LIKE ? OR path LIKE ?", arrayOf("$dir/%", "${folder.path}/%"))
            store.close()
            prefs.edit().putString(audioKey, oldAudio).putString(videoKey, oldVideo).apply()
            folder.deleteRecursively()
        }
    }

    @Test
    fun completedDownload() = withFolder { folder, store ->
        val cert = runner.context.assets.open("fixture.crt").use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
        val keys = KeyStore.getInstance(KeyStore.getDefaultType())
        keys.load(null, null)
        keys.setCertificateEntry("test", cert)
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        trust.init(keys)
        val ssl = SSLContext.getInstance("TLS")
        ssl.init(null, trust.trustManagers, null)
        val previous = HttpsURLConnection.getDefaultSSLSocketFactory()
        try {
            HttpsURLConnection.setDefaultSSLSocketFactory(ssl.socketFactory)
            open(true) { activity ->
                expect(activity, emptyList())
                val file = File(folder, "New recording.m4a")
                check(file.createNewFile())
                val uri = Uri.fromFile(file)
                val storage = StoredFileHelper(context, Uri.fromFile(folder), uri, "audio")
                val url = "https://127.0.0.1/videos/watch/finished"
                val info = StreamInfo(3, url, url, StreamType.AUDIO_STREAM, "finished", "New recording", 0)
                DownloadManagerService.startMission(
                    context, arrayOf("https://127.0.0.1:18443/audio.m4a"), storage, 'a', 1, info, null, null, 0L,
                    arrayListOf(MissionRecoveryInfo(MediaFormat.M4A))
                )
                expect(activity, listOf(file))
                check(file.readBytes().contentEquals(runner.context.assets.open("tone.m4a").use { it.readBytes() }))
                store.completedMedia().use { cursor ->
                    check(cursor.moveToFirst() && cursor.getString(1) == uri.toString())
                }
            }
        } finally {
            HttpsURLConnection.setDefaultSSLSocketFactory(previous)
        }
    }

    internal fun playMigratedFileOffline(audio: Boolean, filename: String) {
        val network = context.getSystemService(ConnectivityManager::class.java)!!
        await("Airplane mode") {
            Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1 && network.activeNetwork == null
        }
        open(audio) { activity ->
            await("Show migrated $filename") {
                val list = activity.findViewById<ListView>(R.id.download_rows)
                list.adapter != null && list.count == 1 && list.getItemAtPosition(0).toString() == filename
            }
            tapPlaylistRow(activity, filename)
            if (audio) {
                SystemClock.sleep(750)
                runner.runOnMainSync { holder.tryBindIfNeeded(context.applicationContext) }
            }
            await("Decode migrated $filename") {
                val player = holder.player.orElse(null) ?: return@await false
                val engine = player.exoPlayer ?: return@await false
                engine.isPlaying && if (audio) {
                    player.audioPlayerSelected() && engine.videoFormat == null && (engine.audioDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
                } else {
                    player.videoPlayerSelected() && (engine.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
                }
            }
        }
    }

    @Test
    fun audioAllOffline() = verify(true, true)

    @Test
    fun videoAllOffline() = verify(false, true)

    @Test
    fun audioRowOffline() = verify(true, false)

    @Test
    fun videoRowOffline() = verify(false, false)

    private fun verify(audio: Boolean, all: Boolean) = withFolder { folder, store ->
        val network = context.getSystemService(ConnectivityManager::class.java)!!
        await("Airplane mode") {
            Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1 && network.activeNetwork == null
        }
        fun copy(name: String, asset: String): File {
            val file = File(folder, name)
            runner.context.assets.open(asset).use { input -> file.outputStream().use { input.copyTo(it) } }
            return file
        }
        // The overlapping folder, suffixes and catalog kinds cannot identify the tracks.
        val sounds = listOf(copy("Record 1.mp4", "tone.m4a"), copy("Record 2.m4a", "tone.m4a"), copy("Record 3.opus", "tone.opus"))
        val movies = listOf(copy("Movie 1.m4a", "offline.mp4"), copy("Movie 2.mp4", "offline.mp4"), copy("Movie 3.mp4", "offline.mp4"))
        val files = if (audio) sounds else movies
        val removed = copy("Remove.mp4", if (audio) "tone.m4a" else "offline.mp4")
        copy("unfinished.m4a.part", "tone.m4a")
        File(folder, "empty.mp4").createNewFile()
        File(folder, "bad.m4a").writeText("not a media file")
        fun record(path: String, timestamp: Long) {
            store.writableDatabase.execSQL(
                "INSERT INTO finished_missions(path,url,bytes_downloaded,timestamp,kind) VALUES (?,?,?,?,?)",
                arrayOf<Any>(path, "https://127.0.0.1/videos/watch/list", files.first().length(), timestamp, if (audio) "v" else "a")
            )
        }
        record(files.first().path, 85)
        record(Uri.fromFile(files.first()).toString(), 86)
        open(audio) { activity ->
            expect(activity, files + removed)
            check(removed.delete())
            tapVisible("Refresh") { activity.findViewById<View>(R.id.refresh_downloads) }
            expect(activity, files)
            val index = if (all) 0 else 1
            if (all) {
                val shot = runner.uiAutomation.takeScreenshot() ?: error("No screenshot")
                File(context.getExternalFilesDir(null), if (audio) "audio-list.png" else "video-list.png").outputStream().use {
                    shot.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                shot.recycle()
                tapVisible("Play All") { activity.findViewById<View>(R.id.play_all_downloads) }
            } else {
                tapPlaylistRow(activity, files[index].name)
            }
            // The audio button starts only the service. Observe it without creating it.
            if (audio) {
                SystemClock.sleep(750)
                runner.runOnMainSync { holder.tryBindIfNeeded(context.applicationContext) }
            }
            for (position in index..index + 1) {
                await("Decode ${files[position].name} in order") {
                    val player = holder.player.orElse(null) ?: return@await false
                    val engine = player.exoPlayer ?: return@await false
                    val queue = player.playQueue ?: return@await false
                    if (!engine.isPlaying || queue.index != position || engine.currentPosition < 150) return@await false
                    assertEquals(files.map { Uri.fromFile(it).toString() }, queue.streams.map { it.url })
                    if (engine.currentMediaItem?.localConfiguration?.uri != Uri.fromFile(files[position])) return@await false
                    if (audio) {
                        player.audioPlayerSelected() && engine.videoFormat == null && (engine.audioDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
                    } else {
                        player.videoPlayerSelected() && (engine.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
                    }
                }
            }
        }
    }
}
