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

class LocalVideoTest {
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
