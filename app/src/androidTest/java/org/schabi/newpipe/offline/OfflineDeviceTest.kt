// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.offline

import android.net.Uri
import android.os.SystemClock
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileNotFoundException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.MainActivity
import org.schabi.newpipe.database.AppDatabase
import org.schabi.newpipe.database.stream.model.StreamEntity
import org.schabi.newpipe.database.stream.model.StreamStateEntity
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.local.playlist.LocalPlaylistManager
import org.schabi.newpipe.player.helper.PlayerHolder
import org.schabi.newpipe.player.playqueue.SinglePlayQueue
import org.schabi.newpipe.util.NavigationHelper
import us.shandian.giga.get.sqlite.FinishedMissionStore

class OfflineDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun playlistAndProgressSurviveDatabaseReopen() {
        val name = "offline-test.db"
        fun open() = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .setDriver(BundledSQLiteDriver()).build()

        context.deleteDatabase(name)
        val rows = listOf("content://media/video/2", "file:///storage/movie.mp4").map {
            StreamEntity(serviceId = 0, url = it, title = it, streamType = StreamType.VIDEO_STREAM, duration = 120, uploader = "")
        }
        val db = open()
        try {
            val manager = LocalPlaylistManager(db)
            manager.createPlaylist("Offline", rows).blockingGet()
            val id = manager.getPlaylists().blockingFirst().single().uid
            val ids = manager.getPlaylistStreams(id).blockingFirst().map { it.streamId }
            manager.updateJoin(id, ids.reversed()).blockingAwait()
            db.streamStateDAO().upsert(StreamStateEntity(ids.last(), 16000))
        } finally {
            db.close()
        }
        val reopened = open()
        try {
            val manager = LocalPlaylistManager(reopened)
            val playlist = manager.getPlaylists().blockingFirst().single()
            val entries = manager.getPlaylistStreams(playlist.uid).blockingFirst()
            assertEquals("Offline", playlist.orderingName)
            assertEquals(rows.reversed().map { it.url }, entries.map { it.streamEntity.url })
            assertEquals(16000L, entries.first().progressMillis)
        } finally {
            reopened.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun singleAndPlaylistPlayThroughTheMainPlayer() {
        val files = List(2) { File(context.cacheDir, "offline-test-$it.mp4") }
        val urls = List(2) { "https://example.invalid/offline/$it" }
        val locations = files.map { Uri.fromFile(it).toString() }
        val store = FinishedMissionStore(context)
        try {
            files.forEachIndexed { i, file ->
                instrumentation.context.assets.open("offline.mp4").use { input ->
                    file.outputStream().use { input.copyTo(it) }
                }
                store.writableDatabase.execSQL(
                    "INSERT INTO finished_missions(path,url,bytes_downloaded,timestamp,kind) VALUES (?,?,?,?,'v')",
                    arrayOf<Any>(locations[i], urls[i], file.length(), System.currentTimeMillis())
                )
            }
            val direct = LocalPlayback.info(0, locations.first()).blockingGet()
            val linked = LocalPlayback.info(0, urls.first()).blockingGet()
            assertEquals(direct.videoStreams.single().content, linked.videoStreams.single().content)
            assertEquals(locations.first(), linked.videoStreams.single().content)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { NavigationHelper.playOnMainPlayer(it, SinglePlayQueue(direct)) }
                awaitPlayback(1, 0)
                val items = urls.map { StreamInfoItem(0, it, "offline", StreamType.VIDEO_STREAM) }
                scenario.onActivity { NavigationHelper.playOnMainPlayer(it, SinglePlayQueue(items, 0)) }
                awaitPlayback(2, 0)
                awaitPlayback(2, 1)
                scenario.onActivity { PlayerHolder.getInstance().stopService() }
            }
            files.first().delete()
            LocalPlayback.info(0, urls.first()).test().assertError(FileNotFoundException::class.java)
        } finally {
            locations.forEach { store.writableDatabase.delete("finished_missions", "path=?", arrayOf(it)) }
            store.close()
            files.forEach { it.delete() }
        }
    }

    private fun awaitPlayback(size: Int, index: Int) {
        val deadline = SystemClock.elapsedRealtime() + 25000
        var playing = false
        while (!playing && SystemClock.elapsedRealtime() < deadline) {
            instrumentation.runOnMainSync {
                val holder = PlayerHolder.getInstance()
                playing = holder.isPlaying && holder.queueSize == size && holder.queuePosition == index
            }
            SystemClock.sleep(100)
        }
        assertTrue("Expected playback at index $index in queue of size $size", playing)
    }
}
