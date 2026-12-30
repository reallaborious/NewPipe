// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.download

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.preference.PreferenceManager
import com.google.android.exoplayer2.ExoPlayer
import com.google.android.exoplayer2.MediaItem
import com.google.android.exoplayer2.PlaybackException
import com.google.android.exoplayer2.Player
import com.google.android.exoplayer2.audio.AudioAttributes
import com.google.android.exoplayer2.source.ProgressiveMediaSource
import com.google.android.exoplayer2.ui.PlayerView
import com.google.android.exoplayer2.upstream.ContentDataSource
import com.google.android.exoplayer2.upstream.FileDataSource
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.disposables.Disposable
import io.reactivex.rxjava3.schedulers.Schedulers
import org.schabi.newpipe.R
import org.schabi.newpipe.player.helper.ChannelSpeeds

class LocalVideoActivity : Activity() {
    private lateinit var surface: PlayerView
    private var player: ExoPlayer? = null
    private var position = 0L
    private var resume = true
    private var lookup: Disposable? = null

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
        val source = intent.getStringExtra(SOURCE)
        val context = applicationContext
        val defaultSpeed = ChannelSpeeds.global(context)
        lookup = Single.fromCallable {
            val owner = ChannelSpeeds.local(context, null, source, uri)
            ChannelSpeeds.saved(PreferenceManager.getDefaultSharedPreferences(context), owner) ?: defaultSpeed
        }.subscribeOn(Schedulers.io()).onErrorReturnItem(defaultSpeed).observeOn(AndroidSchedulers.mainThread())
            .subscribe { speed ->
                engine.setPlaybackSpeed(speed)
                engine.playWhenReady = resume
                engine.prepare()
            }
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
        lookup?.dispose()
        rememberPosition()
        surface.player = null
        player?.release()
        player = null
        surface.keepScreenOn = false
        super.onStop()
    }

    companion object {
        private const val SOURCE = "download_source"

        @JvmStatic
        @JvmOverloads
        fun play(context: Context, uri: Uri, source: String? = null) {
            context.startActivity(Intent(context, LocalVideoActivity::class.java).setData(uri).putExtra(SOURCE, source))
        }
    }
}
