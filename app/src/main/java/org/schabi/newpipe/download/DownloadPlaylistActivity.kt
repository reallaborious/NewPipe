// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.download

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.disposables.Disposable
import io.reactivex.rxjava3.schedulers.Schedulers
import org.schabi.newpipe.R
import org.schabi.newpipe.databinding.ActivityDownloadPlaylistBinding
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.player.playqueue.SinglePlayQueue
import org.schabi.newpipe.util.NavigationHelper
import org.schabi.newpipe.util.ThemeHelper
import us.shandian.giga.service.DownloadManagerService
import us.shandian.giga.service.DownloadManagerService.DownloadManagerBinder

class DownloadPlaylistActivity : AppCompatActivity(), ServiceConnection {
    private lateinit var binding: ActivityDownloadPlaylistBinding
    private val audio by lazy { intent.getBooleanExtra(AUDIO, false) }
    private var binder: DownloadManagerBinder? = null
    private var bound = false
    private var scan: Disposable? = null
    private var rows = emptyList<StreamInfoItem>()
    private val listener = Handler.Callback {
        if (it.what == DownloadManagerService.MESSAGE_FINISHED || it.what == DownloadManagerService.MESSAGE_DELETED) {
            refresh()
        }
        true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeHelper.setTheme(this)
        super.onCreate(savedInstanceState)
        binding = ActivityDownloadPlaylistBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbarLayout.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        setTitle(if (audio) R.string.local_playing_audio else R.string.downloaded_videos)
        binding.toolbarLayout.toolbar.setNavigationOnClickListener { finish() }
        binding.refreshDownloads.setOnClickListener { refresh() }
        binding.playAllDownloads.setOnClickListener { refresh(playAll = true) }
        binding.downloadRows.setOnItemClickListener { _, _, index, _ -> play(index) }
    }

    override fun onStart() {
        super.onStart()
        bound = bindService(Intent(this, DownloadManagerService::class.java), this, Context.BIND_AUTO_CREATE)
        if (!bound) showError()
    }

    override fun onServiceConnected(name: ComponentName, service: IBinder) {
        binder = service as DownloadManagerBinder
        binder?.addMissionEventListener(listener)
        refresh()
    }

    override fun onServiceDisconnected(name: ComponentName) {
        binder = null
        scan?.dispose()
        showError()
    }

    override fun onStop() {
        scan?.dispose()
        binder?.removeMissionEventListener(listener)
        binder = null
        if (bound) unbindService(this)
        bound = false
        super.onStop()
    }

    private fun showError() {
        binding.progress.visibility = View.GONE
        binding.status.setText(R.string.downloads_skipped)
        binding.status.visibility = View.VISIBLE
    }

    private fun refresh(selected: String? = null, playAll: Boolean = false) {
        val manager = binder?.downloadManager ?: return
        val catalog = DownloadCatalog(applicationContext, manager)
        val isAudio = audio
        scan?.dispose()
        binding.progress.visibility = View.VISIBLE
        binding.playAllDownloads.isEnabled = false
        binding.downloadRows.isEnabled = false
        scan = Single.fromCallable { catalog.scan(isAudio) }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ snapshot ->
                val first = binding.downloadRows.firstVisiblePosition
                val offset = binding.downloadRows.getChildAt(0)?.top ?: 0
                rows = snapshot.items
                binding.progress.visibility = View.GONE
                binding.status.visibility = if (snapshot.inaccessible || rows.isEmpty()) View.VISIBLE else View.GONE
                binding.status.setText(if (snapshot.inaccessible) R.string.downloads_skipped else R.string.no_downloads_ready)
                binding.downloadRows.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, rows.map { it.name })
                binding.downloadRows.setSelectionFromTop(first, offset)
                binding.downloadRows.isEnabled = true
                binding.playAllDownloads.isEnabled = rows.isNotEmpty()
                if (selected != null || playAll) {
                    val index = if (playAll && rows.isNotEmpty()) 0 else rows.indexOfFirst { it.url == selected }
                    if (index < 0) {
                        Toast.makeText(this, R.string.local_video_error, Toast.LENGTH_LONG).show()
                    } else {
                        val queue = SinglePlayQueue(rows, index)
                        if (audio) {
                            NavigationHelper.playAudioOnly(this, queue)
                            Toast.makeText(this, R.string.background_player_playing_toast, Toast.LENGTH_SHORT).show()
                        } else {
                            NavigationHelper.playOnMainPlayer(this, queue, false)
                        }
                    }
                }
            }, { showError() })
    }

    private fun play(index: Int) {
        // Recheck storage and preserve the tapped identity across removals.
        rows.getOrNull(index)?.let { refresh(it.url) }
    }

    companion object {
        private const val AUDIO = "audio"

        @JvmStatic
        fun open(context: Context, audio: Boolean) {
            context.startActivity(Intent(context, DownloadPlaylistActivity::class.java).putExtra(AUDIO, audio))
        }
    }
}
