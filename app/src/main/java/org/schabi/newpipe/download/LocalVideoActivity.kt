// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.download

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import com.google.android.exoplayer2.ExoPlayer
import com.google.android.exoplayer2.MediaItem
import com.google.android.exoplayer2.PlaybackException
import com.google.android.exoplayer2.Player
import com.google.android.exoplayer2.audio.AudioAttributes
import com.google.android.exoplayer2.source.ProgressiveMediaSource
import com.google.android.exoplayer2.ui.PlayerView
import com.google.android.exoplayer2.upstream.ContentDataSource
import com.google.android.exoplayer2.upstream.FileDataSource
import org.schabi.newpipe.R

class LocalVideoActivity : Activity() {
    private lateinit var surface: PlayerView
    private var player: ExoPlayer? = null
    private var position = 0L
    private var resume = true

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        position = state?.getLong("position") ?: 0L
        resume = state?.getBoolean("resume", true) ?: true
        surface = PlayerView(this)
        setContentView(surface)
    }

    override fun onStart() {
        super.onStart()
        val uri = intent.data ?: return fail()
        val factory = when (uri.scheme) {
            "content" -> ProgressiveMediaSource.Factory { ContentDataSource(this) }
            "file" -> ProgressiveMediaSource.Factory { FileDataSource() }
            else -> return fail()
        }
        val engine = ExoPlayer.Builder(this).build()
        player = engine
        surface.player = engine
        engine.setAudioAttributes(AudioAttributes.DEFAULT, true)
        engine.setHandleAudioBecomingNoisy(true)
        engine.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) = fail()
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                surface.keepScreenOn = isPlaying
            }
        })
        engine.setMediaSource(factory.createMediaSource(MediaItem.fromUri(uri)), position)
        engine.playWhenReady = resume
        engine.prepare()
    }

    private fun fail() {
        Toast.makeText(this, R.string.local_video_error, Toast.LENGTH_LONG).show()
        finish()
    }

    private fun rememberPosition() {
        player?.let {
            position = it.currentPosition
            resume = it.playWhenReady
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        rememberPosition()
        outState.putLong("position", position)
        outState.putBoolean("resume", resume)
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
        rememberPosition()
        surface.player = null
        player?.release()
        player = null
        surface.keepScreenOn = false
        super.onStop()
    }

    companion object {
        @JvmStatic
        fun play(context: Context, uri: Uri) {
            context.startActivity(Intent(context, LocalVideoActivity::class.java).setData(uri))
        }
    }
}
