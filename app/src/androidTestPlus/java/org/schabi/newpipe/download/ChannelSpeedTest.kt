// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.download

import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test
import org.schabi.newpipe.MainActivity
import org.schabi.newpipe.NewPipeDatabase
import org.schabi.newpipe.R
import org.schabi.newpipe.database.stream.model.StreamEntity
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.local.playlist.LocalPlaylistManager
import org.schabi.newpipe.player.PlayQueueActivity
import org.schabi.newpipe.player.helper.ChannelSpeeds
import org.schabi.newpipe.player.helper.PlaybackParameterDialog
import org.schabi.newpipe.player.helper.PlayerHolder
import org.schabi.newpipe.player.ui.MainPlayerUi
import org.schabi.newpipe.settings.ChannelSpeedSettingsFragment
import org.schabi.newpipe.settings.SettingsActivity
import org.schabi.newpipe.util.NavigationHelper

/** Each method runs in a new process on the same disposable API 28 installation. */
class ChannelSpeedTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val context = runner.targetContext
    private val holder = PlayerHolder.getInstance()
    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)
    private val a = "https://www.youtube.com/channel/UCaaaaaaaaaaaaaaaaaaaaaa"
    private val b = "https://www.youtube.com/channel/UCbbbbbbbbbbbbbbbbbbbbbb"

    private fun await(message: String, check: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 22000
        while (SystemClock.elapsedRealtime() < deadline) {
            var done = false
            runner.runOnMainSync { done = check() }
            if (done) return
            SystemClock.sleep(80)
        }
        runner.runOnMainSync {
            val player = holder.player.orElse(null)
            android.util.Log.e(
                "SpeedTest",
                "$message, index=${player?.playQueue?.index}, owner=${player?.let { ChannelSpeeds.current(it) }}, " +
                    "speed=${player?.playbackSpeed} saved=${ChannelSpeeds.entries(prefs)}"
            )
        }
        throw AssertionError(message)
    }

    private fun capture(name: String) {
        runner.waitForIdleSync()
        SystemClock.sleep(350)
        val bitmap = requireNotNull(runner.uiAutomation.takeScreenshot())
        File(context.getExternalFilesDir(null), "$name.png").outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }

    private fun playlist(id: String, audio: Boolean, owners: List<String?>, test: (MainActivity) -> Unit) {
        val network = context.getSystemService(ConnectivityManager::class.java)!!
        await("Airplane mode") {
            Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1 && network.activeNetwork == null
        }
        val folder = File(context.cacheDir, id).apply { check(mkdirs()) }
        val key = context.getString(if (audio) R.string.download_path_audio_key else R.string.download_path_video_key)
        val previous = prefs.getString(key, null)
        prefs.edit().putString(key, Uri.fromFile(folder).toString()).apply()
        val rows = owners.mapIndexed { i, owner ->
            val title = "$id $i"
            val file = File(folder, title + if (audio) ".m4a" else ".mp4")
            runner.context.assets.open(if (audio) "tone.m4a" else "offline.mp4").use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            StreamEntity(
                serviceId = 0,
                url = "https://www.youtube.com/watch?v=${id.padEnd(10, 'x')}$i",
                title = title,
                streamType = StreamType.VIDEO_STREAM,
                duration = 12,
                uploader = "Same name",
                uploaderUrl = owner
            )
        }
        val playlists = LocalPlaylistManager(NewPipeDatabase.getInstance(context))
        playlists.createPlaylist(id, rows).blockingGet()
        val uid = playlists.getPlaylists().blockingFirst().single { it.orderingName == id }.uid
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var main: MainActivity
                scenario.onActivity {
                    main = it
                    NavigationHelper.openLocalPlaylistFragment(it.supportFragmentManager, uid, id)
                }
                tapPlaylistRow(main, rows.first().title)
                test(main)
                // Starting the queue activity can close the original main activity.
                runner.runOnMainSync { holder.stopService() }
            }
        } finally {
            prefs.edit().putString(key, previous).apply()
            folder.deleteRecursively()
        }
    }

    private fun playing(index: Int, speed: Float, audio: Boolean) {
        await("Play item $index at $speed, audio=$audio") {
            val player = holder.player.orElse(null) ?: return@await false
            val engine = player.exoPlayer ?: return@await false
            if (!engine.isPlaying || player.playQueue?.index != index || engine.currentMediaItemIndex != index ||
                engine.currentPosition < 180 || engine.playbackParameters.speed != speed ||
                engine.currentMediaItem?.localConfiguration?.uri?.scheme != "file"
            ) {
                return@await false
            }
            if (audio) {
                // The full app keeps the main renderer for a potentially mixed playlist.
                // Single audio items use the dedicated background player.
                val correctMode = if (player.playQueue?.size() == 1) player.audioPlayerSelected() else player.videoPlayerSelected()
                correctMode && engine.videoFormat == null && (engine.audioDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
            } else {
                player.videoPlayerSelected() && (engine.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
            }
        }
    }

    private fun tapDialog(activity: AppCompatActivity, id: Int) {
        val resource = context.resources.getResourceEntryName(id)
        tapVisible("speed dialog $resource") {
            activity.supportFragmentManager.fragments.filterIsInstance<PlaybackParameterDialog>()
                .firstOrNull()?.dialog?.findViewById<View>(id)
        }
    }

    private fun choose(activity: AppCompatActivity, steps: Int) {
        await("Identified channel in speed dialog") {
            val dialog = activity.supportFragmentManager.fragments.filterIsInstance<PlaybackParameterDialog>().firstOrNull()?.dialog
            val checkbox = dialog?.findViewById<CheckBox>(R.id.rememberChannelSpeed)
            checkbox?.isShown == true && checkbox.text.contains("Same name")
        }
        repeat(steps) {
            tapDialog(activity, R.id.tempoStepUp)
            val expected = ChannelSpeeds.rounded(1.1f + 0.25f * (it + 1))
            await("Preview $expected without changing default") {
                holder.player.orElse(null)?.playbackSpeed == expected && ChannelSpeeds.global(context) == 1.1f
            }
        }
        tapDialog(activity, R.id.rememberChannelSpeed)
        await("Channel checkbox selected") {
            activity.supportFragmentManager.fragments.filterIsInstance<PlaybackParameterDialog>().firstOrNull()
                ?.dialog?.findViewById<CheckBox>(R.id.rememberChannelSpeed)?.isChecked == true
        }
        capture(if (steps == 1) "speed-audio" else "speed-video")
        tapDialog(activity, android.R.id.button1)
    }

    private fun videoControls(activity: MainActivity) {
        runner.runOnMainSync {
            holder.player.get().UIs().get(MainPlayerUi::class.java).get().showControls(0)
        }
        tapVisible("main video speed") { activity.findViewById<View>(R.id.playbackSpeed) }
    }

    private fun saved(expected: Map<String, Float>) {
        await("Expected overrides $expected") {
            ChannelSpeeds.entries(prefs).associate { it.channel.url to it.speed } == expected
        }
        assertEquals(1.1f, ChannelSpeeds.global(context), 0f)
        val differentService = ChannelSpeeds.channel(1, a, "Same name")
        check(ChannelSpeeds.saved(prefs, differentService) == null)
    }

    @Test
    fun saveAudioOffline() {
        prefs.edit().putFloat(context.getString(R.string.playback_speed_key), 1.1f).apply()
        playlist("speedA", true, listOf(a)) {
            playing(0, 1.1f, true)
            runner.runOnMainSync { holder.player.get().exoPlayer!!.pause() }
            ActivityScenario.launch(PlayQueueActivity::class.java).use { scenario ->
                lateinit var queue: PlayQueueActivity
                scenario.onActivity { queue = it }
                tapVisible("audio queue speed") { queue.findViewById<View>(R.id.action_playback_speed) }
                choose(queue, 1)
                saved(mapOf(a to 1.35f))
                runner.runOnMainSync { holder.player.get().exoPlayer!!.play() }
                playing(0, 1.35f, true)
            }
        }
    }

    @Test
    fun videoQueueOffline() {
        saved(mapOf(a to 1.35f))
        playlist("speedB", false, listOf(b, "$a/", null)) { main ->
            playing(0, 1.1f, false)
            runner.runOnMainSync { holder.player.get().exoPlayer!!.pause() }
            videoControls(main)
            choose(main, 2)
            saved(mapOf(a to 1.35f, b to 1.6f))
            runner.runOnMainSync { holder.player.get().exoPlayer!!.play() }
            playing(0, 1.6f, false)
            playing(1, 1.35f, false)
            // An editor opened on A must not save to the next (unknown) stream.
            videoControls(main)
            tapDialog(main, R.id.tempoStepUp)
            playing(2, 1.1f, false)
            tapDialog(main, android.R.id.button1)
            saved(mapOf(a to 1.35f, b to 1.6f))
            playing(2, 1.1f, false)
        }
    }

    @Test
    fun editSettingsOffline() {
        saved(mapOf(a to 1.35f, b to 1.6f))
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            lateinit var activity: SettingsActivity
            scenario.onActivity { activity = it }
            fun tapText(text: String) {
                tapVisible(text) {
                    val views = ArrayList<View>()
                    activity.window.decorView.findViewsWithText(views, text, View.FIND_VIEWS_WITH_TEXT)
                    views.filterIsInstance<TextView>().firstOrNull { it.isShown && it.text.contains(text) }
                }
            }
            fun editor() = (activity.supportFragmentManager.findFragmentById(R.id.settings_fragment_holder) as? ChannelSpeedSettingsFragment)?.editor
            tapText(context.getString(R.string.settings_category_video_audio_title))
            tapText(context.getString(R.string.channel_speed_title))
            await("Settings page visible") { activity.supportFragmentManager.findFragmentById(R.id.settings_fragment_holder) is ChannelSpeedSettingsFragment }
            capture("speed-settings")
            tapText(a)
            tapVisible("edit speed") { editor()?.findViewById<View>(R.id.channel_speed_input) }
            runner.runOnMainSync { editor()!!.findViewById<EditText>(R.id.channel_speed_input)!!.setText("1.75") }
            tapVisible("save edit") { editor()?.findViewById<View>(android.R.id.button1) }
            saved(mapOf(a to 1.75f, b to 1.6f))
            tapText(b)
            tapVisible("remove override") { editor()?.findViewById<View>(android.R.id.button3) }
            saved(mapOf(a to 1.75f))
        }
    }

    @Test
    fun restartOffline() {
        saved(mapOf(a to 1.75f))
        playlist("single", true, listOf(a)) {
            playing(0, 1.75f, true)
        }
    }

    private fun verifySavedState(url: String) {
        runner.runOnMainSync {
            val stream = holder.player.get().currentStreamInfo.get() as DownloadPlayback.LocalInfo
            val state = Bundle().apply { putSerializable("stream", stream) }
            val parcel = Parcel.obtain()
            try {
                parcel.writeBundle(state)
                parcel.setDataPosition(0)
                val restored = requireNotNull(parcel.readBundle(stream.javaClass.classLoader))
                    .getSerializable("stream") as DownloadPlayback.LocalInfo
                assertEquals(url, restored.channel?.url)
                assertEquals(stream.location, restored.location)
            } finally {
                parcel.recycle()
            }
        }
    }

    @Test
    fun audioQueueOffline() {
        saved(mapOf(a to 1.75f))
        playlist("restarted", true, listOf(a, b)) {
            playing(0, 1.75f, true)
            verifySavedState(a)
            playing(1, 1.1f, true)
            verifySavedState(b)
        }
    }
}
