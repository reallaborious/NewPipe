// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.download

import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.exoplayer2.Player
import com.google.android.exoplayer2.ui.PlayerView
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.MainActivity
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.player.helper.PlayerHolder
import org.schabi.newpipe.util.InfoCache
import org.schabi.newpipe.util.NavigationHelper
import us.shandian.giga.get.sqlite.FinishedMissionStore

class LocalVideoTest {
    @Test
    fun normalListSelectionPrefersDownloadThenStreamsAfterDeletion() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val file = File(context.cacheDir, "downloaded.mp4")
        val url = "https://www.youtube.com/watch?v=abcdefghijk"
        val location = Uri.fromFile(file).toString()
        val store = FinishedMissionStore(context)
        val cache = InfoCache.getInstance()
        val remote = object : StreamInfo(0, url, url, StreamType.VIDEO_STREAM, "abcdefghijk", "Online", 0) {}
        try {
            instrumentation.context.assets.open("offline.mp4").use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            cache.putInfo(0, url, remote, InfoCache.Type.STREAM)
            fun insert(path: String, kind: String, time: Long) {
                store.writableDatabase.execSQL(
                    "INSERT INTO finished_missions(path,url,bytes_downloaded,timestamp,kind) VALUES (?,?,?,?,?)",
                    arrayOf<Any>(path, "https://youtu.be/abcdefghijk?t=1", file.length(), time, kind)
                )
            }
            insert(location, "v", 1L)
            insert("$location.missing", "v", 2L)
            insert("$location.audio", "a", 3L)
            val local = DownloadPlayback.stream(0, url, "Local", false).blockingGet()
            assertTrue(DownloadPlayback.isLocal(local))
            assertTrue(local.videoStreams.single().content == location)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity {
                    NavigationHelper.openVideoDetailFragment(it, it.supportFragmentManager, 0, url, "Local", null, false)
                }
                val deadline = android.os.SystemClock.elapsedRealtime() + 25000
                var started = false
                while (!started && android.os.SystemClock.elapsedRealtime() < deadline) {
                    instrumentation.runOnMainSync { started = PlayerHolder.getInstance().isPlaying }
                    android.os.SystemClock.sleep(100)
                }
                scenario.onActivity { PlayerHolder.getInstance().stopService() }
                assertTrue("Main player did not play the downloaded file", started)
            }
            assertTrue(file.delete())
            cache.putInfo(0, url, remote, InfoCache.Type.STREAM)
            assertTrue(remote === DownloadPlayback.stream(0, url, "Online", false).blockingGet())
            DownloadPlayback.stream(0, location, "Device file", false).test().assertError(java.io.IOException::class.java)
        } finally {
            cache.removeInfo(0, url, InfoCache.Type.STREAM)
            store.writableDatabase.delete("finished_missions", "path IN (?,?,?)", arrayOf(location, "$location.missing", "$location.audio"))
            store.close()
            file.delete()
        }
    }

    @Test
    fun rendersLocalRecording() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val file = File(context.cacheDir, "recording.mp4")
        try {
            instrumentation.context.assets.open("offline.mp4").use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            val intent = Intent(context, LocalVideoActivity::class.java).setData(Uri.fromFile(file))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ActivityScenario.launch<LocalVideoActivity>(intent).use { scenario ->
                val ready = CountDownLatch(1)
                scenario.onActivity { activity ->
                    val root = activity.findViewById<ViewGroup>(android.R.id.content)
                    val engine = (root.getChildAt(0) as PlayerView).player!!
                    engine.addListener(object : Player.Listener {
                        override fun onRenderedFirstFrame() = ready.countDown()
                    })
                    if (engine.isPlaying && engine.videoSize.width > 0) ready.countDown()
                }
                assertTrue("Local video did not start", ready.await(20, TimeUnit.SECONDS))
            }
        } finally {
            file.delete()
        }
    }
}
