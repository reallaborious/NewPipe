// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.offline

import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.disposables.SerialDisposable
import io.reactivex.rxjava3.schedulers.Schedulers
import org.schabi.newpipe.NewPipeDatabase
import org.schabi.newpipe.R
import org.schabi.newpipe.RouterActivity
import org.schabi.newpipe.database.playlist.PlaylistMetadataEntry
import org.schabi.newpipe.database.stream.model.StreamEntity
import org.schabi.newpipe.databinding.FragmentOfflineBinding
import org.schabi.newpipe.databinding.OfflineRowBinding
import org.schabi.newpipe.local.dialog.PlaylistDialog
import org.schabi.newpipe.local.playlist.LocalPlaylistManager
import org.schabi.newpipe.player.playqueue.SinglePlayQueue
import org.schabi.newpipe.util.NavigationHelper

class OfflineFragment : Fragment(R.layout.fragment_offline) {
    private val tasks = CompositeDisposable()
    private val scan = SerialDisposable()
    private val manager by lazy { LocalPlaylistManager(NewPipeDatabase.getInstance(requireContext())) }
    private var videos = emptyList<Row>()
    private var playlists = emptyList<Row>()
    private val adapter = LibraryAdapter()

    private val picker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data ?: return@registerForActivityResult
        if (result.resultCode != android.app.Activity.RESULT_OK) return@registerForActivityResult
        val uris = data.clipData?.let { clips ->
            List(clips.itemCount) { clips.getItemAt(it).uri }
        } ?: listOfNotNull(data.data)
        uris.forEach {
            runCatching { LocalPlayback.remember(requireContext(), it) }
                .onFailure { message(R.string.offline_grant) }
        }
        refresh()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ui = FragmentOfflineBinding.bind(view)
        ui.library.adapter = adapter
        ui.refreshLibrary.setOnRefreshListener { refresh() }
        ui.addVideos.setOnClickListener {
            picker.launch(
                Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "video/*"
                    putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
            )
        }
        ui.downloadLink.setOnClickListener { download() }
        ui.downloads.setOnClickListener { NavigationHelper.openDownloads(requireActivity()) }
        ui.queue.setOnClickListener { NavigationHelper.openPlayQueue(requireContext()) }
        tasks.add(
            manager.getPlaylists().observeOn(AndroidSchedulers.mainThread()).subscribe({ entries ->
                playlists = entries.map { playlistRow(it) }
                render()
            }, { message(R.string.offline_error) })
        )
    }

    override fun onResume() {
        super.onResume()
        (requireActivity() as AppCompatActivity).supportActionBar?.apply {
            setDisplayShowTitleEnabled(true)
            setTitle(R.string.app_name)
        }
        refresh()
    }

    private fun refresh() {
        val context = requireContext().applicationContext
        scan.set(
            Single.fromCallable {
                LocalPlayback.index(context).videos.map { video ->
                    val name = LocalPlayback.title(context, Uri.parse(video.location))
                    Row(name, R.drawable.ic_movie, {
                        NavigationHelper.openVideoDetailFragment(
                            requireContext(),
                            parentFragmentManager,
                            0,
                            video.location,
                            name,
                            null,
                            false
                        )
                    }, { videoActions(name, video.location) })
                }.sortedBy { it.label.lowercase() }
            }.subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread())
                .doFinally { view?.let { FragmentOfflineBinding.bind(it).refreshLibrary.isRefreshing = false } }
                .subscribe({
                    videos = it
                    render()
                }, { message(R.string.offline_error) })
        )
    }

    private fun render() {
        adapter.rows = buildList {
            add(Row(getString(R.string.playlists), header = true))
            addAll(playlists.ifEmpty { listOf(Row(getString(R.string.offline_no_playlists))) })
            add(Row(getString(R.string.offline_videos), header = true))
            addAll(videos.ifEmpty { listOf(Row(getString(R.string.offline_empty))) })
        }
        adapter.notifyDataSetChanged()
    }

    private fun playlistRow(item: PlaylistMetadataEntry): Row {
        val name = item.orderingName.orEmpty()
        return Row(getString(R.string.offline_count, name, item.streamCount), R.drawable.ic_playlist_play, {
            NavigationHelper.openLocalPlaylistFragment(parentFragmentManager, item.uid, name)
        }, {
            AlertDialog.Builder(requireContext()).setTitle(name).setMessage(R.string.delete_playlist_prompt)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.delete) { _, _ ->
                    tasks.add(
                        manager.updatePlaylists(emptyList(), listOf(item.uid))
                            .observeOn(AndroidSchedulers.mainThread())
                            .subscribe({}, { message(R.string.offline_error) })
                    )
                }.show()
        })
    }

    private fun videoActions(name: String, location: String) {
        val options = listOf(R.string.add_to_playlist, R.string.enqueue, R.string.background_player, R.string.popup_player)
        AlertDialog.Builder(requireContext()).setTitle(name)
            .setItems(options.map { getString(it) }.toTypedArray()) { _, choice ->
                tasks.add(
                    LocalPlayback.info(0, location).subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread())
                        .subscribe({ info ->
                            val queue = SinglePlayQueue(info)
                            when (options[choice]) {
                                R.string.add_to_playlist -> tasks.add(
                                    PlaylistDialog.createCorrespondingDialog(requireContext(), listOf(StreamEntity(info))) {
                                        it.show(parentFragmentManager, "add")
                                    }
                                )

                                R.string.enqueue -> NavigationHelper.enqueueOnPlayer(requireContext(), queue)

                                R.string.background_player -> NavigationHelper.playOnBackgroundPlayer(requireContext(), queue, true)

                                R.string.popup_player -> NavigationHelper.playOnPopupPlayer(requireContext(), queue, true)
                            }
                        }, { message(R.string.offline_missing) })
                )
            }.show()
    }

    private fun download() {
        val input = EditText(requireContext()).apply {
            hint = getString(R.string.offline_url)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        AlertDialog.Builder(requireContext()).setTitle(R.string.offline_link).setView(input)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.download) { _, _ ->
                startActivity(Intent(requireContext(), RouterActivity::class.java).setData(Uri.parse(input.text.toString().trim())))
            }.show()
    }

    private fun message(resource: Int) = Toast.makeText(requireContext(), resource, Toast.LENGTH_LONG).show()

    override fun onDestroyView() {
        scan.set(null)
        tasks.clear()
        super.onDestroyView()
    }

    private data class Row(
        val label: String,
        val icon: Int = 0,
        val select: (() -> Unit)? = null,
        val more: (() -> Unit)? = null,
        val header: Boolean = false
    )

    private inner class LibraryAdapter : BaseAdapter() {
        var rows = emptyList<Row>()
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = getItem(position)
            val ui = convertView?.let { OfflineRowBinding.bind(it) } ?: OfflineRowBinding.inflate(layoutInflater, parent, false)
            ui.label.text = row.label
            ui.label.setTypeface(null, if (row.header) Typeface.BOLD else Typeface.NORMAL)
            ui.label.setCompoundDrawablesRelativeWithIntrinsicBounds(row.icon, 0, 0, 0)
            ui.actions.visibility = if (row.more == null) View.GONE else View.VISIBLE
            ui.actions.setOnClickListener { row.more?.invoke() }
            ui.root.setOnClickListener { row.select?.invoke() }
            ui.root.isClickable = row.select != null
            ui.root.setOnLongClickListener {
                row.more?.invoke()
                row.more != null
            }
            return ui.root
        }
    }
}
