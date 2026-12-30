// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.player.helper

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.preference.PreferenceManager
import com.google.android.exoplayer2.PlaybackParameters
import java.io.Serializable
import org.json.JSONObject
import org.schabi.newpipe.NewPipeDatabase
import org.schabi.newpipe.R
import org.schabi.newpipe.download.DownloadPlayback
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.player.Player

/** Keys use the service and extractor channel URL. Display labels never identify channels. */
object ChannelSpeeds {
    private const val PREFIX = "channel_speed_v1:"
    private const val DOWNLOADS = "download_channel_info"

    // LocalInfo travels through the same saved-state Bundle as other StreamInfo items.
    data class Channel(val service: Int, val url: String, val name: String) : Serializable {
        val key: String get() = "$PREFIX$service:$url"
    }

    data class Entry(val channel: Channel, val speed: Float)

    fun channel(service: Int, url: String?, name: String?): Channel? {
        val link = url?.trim()?.trimEnd('/') ?: return null
        val uri = Uri.parse(link)
        if (service < 0 || uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank() || uri.pathSegments.isEmpty()) return null
        return Channel(service, link, name?.takeIf { it.isNotBlank() } ?: link)
    }

    private fun fromInfo(info: StreamInfo): Channel? {
        // A PeerTube account can own several video channels.
        if (info.serviceId == ServiceList.PeerTube.serviceId) {
            channel(info.serviceId, info.subChannelUrl, info.subChannelName)?.let { return it }
        }
        return channel(info.serviceId, info.uploaderUrl, info.uploaderName)
    }

    fun current(player: Player): Channel? {
        val info = player.currentStreamInfo.orElse(null) ?: return null
        if (info is DownloadPlayback.LocalInfo) info.channel?.let { return it }
        fromInfo(info)?.let { return it }
        val item = player.playQueue?.item ?: return null
        if (item.serviceId != info.serviceId || item.url != info.url) return null
        return channel(item.serviceId, item.uploaderUrl, item.uploader)
    }

    @JvmStatic
    fun rememberDownload(context: Context, info: StreamInfo, uri: Uri) {
        val owner = fromInfo(info) ?: return
        val json = JSONObject().put("service", owner.service).put("channel", owner.url).put("name", owner.name)
            .put("source", info.url).toString()
        context.getSharedPreferences(DOWNLOADS, Context.MODE_PRIVATE).edit()
            .putString("url:${info.serviceId}:${info.url}", json).putString("uri:$uri", json).apply()
    }

    // This lookup is performed only on local playback I/O threads.
    fun local(context: Context, service: Int?, source: String?, uri: Uri): Channel? {
        val metadata = context.getSharedPreferences(DOWNLOADS, Context.MODE_PRIVATE)
        val stored = metadata.getString("url:$service:$source", null) ?: metadata.getString("uri:$uri", null)
        if (stored != null) {
            val json = runCatching { JSONObject(stored) }.getOrNull()
            if (json != null && (source == null || json.optString("source") == source) &&
                (service == null || json.optInt("service") == service)
            ) {
                channel(json.optInt("service"), json.optString("channel"), json.optString("name"))?.let { return it }
            }
        }
        if (source == null) return null
        val rows = NewPipeDatabase.getInstance(context).streamDAO().downloadOwners(source)
        val row = rows.singleOrNull { service == null || it.serviceId == service } ?: return null
        return channel(row.serviceId, row.uploaderUrl, row.uploader)
    }

    fun entries(prefs: SharedPreferences): List<Entry> = prefs.all.mapNotNull { (key, value) ->
        if (!key.startsWith(PREFIX) || value !is String) return@mapNotNull null
        val id = key.removePrefix(PREFIX)
        val service = id.substringBefore(':').toIntOrNull() ?: return@mapNotNull null
        val name = value.substringAfter('\n', "")
        val owner = channel(service, id.substringAfter(':'), name) ?: return@mapNotNull null
        val speed = parse(value) ?: return@mapNotNull null
        Entry(owner, speed)
    }.sortedBy { it.channel.name.lowercase() }

    private fun parse(text: String?) = text?.substringBefore('\n')?.toFloatOrNull()?.takeIf { it in 0.1f..3f }

    fun saved(prefs: SharedPreferences, owner: Channel?) = owner?.let { parse(prefs.getString(it.key, null)) }

    fun save(prefs: SharedPreferences, owner: Channel, speed: Float?) {
        val editor = prefs.edit()
        if (speed == null) {
            editor.remove(owner.key)
        } else {
            require(speed in 0.1f..3f)
            editor.putString(owner.key, "${rounded(speed)}\n${owner.name}")
        }
        editor.apply()
    }

    fun rounded(value: Float) = Math.round(value * 100f) / 100f

    fun global(context: Context): Float = PreferenceManager.getDefaultSharedPreferences(context)
        .getFloat(context.getString(R.string.playback_speed_key), 1f)

    @JvmStatic
    fun restore(player: Player) {
        val engine = player.exoPlayer ?: return
        val speed = saved(player.prefs, current(player)) ?: global(player.context)
        if (engine.playbackParameters.speed != speed) engine.setPlaybackSpeed(speed)
    }

    @JvmStatic
    fun preferenceChanged(player: Player, key: String?) {
        if (key == null || key == current(player)?.key || key == player.context.getString(R.string.playback_speed_key)) {
            restore(player)
        }
    }
}

/** Pin the editor to its original stream. A late OK must never change the next item. */
class ChannelSpeedSession(private val player: Player) {
    private val info = player.currentStreamInfo.orElse(null)
    private val engine = player.exoPlayer
    private val owner = ChannelSpeeds.current(player)
    private val initial = ChannelSpeeds.saved(player.prefs, owner)
    private val global = ChannelSpeeds.global(player.context)
    private val pitch = player.playbackPitch
    private val skip = player.playbackSkipSilence
    val label = owner?.name
    val hasOverride = initial != null
    private var closed = false

    private fun active() = !closed && engine != null && player.exoPlayer === engine &&
        player.currentStreamInfo.orElse(null) === info && ChannelSpeeds.current(player)?.key == owner?.key &&
        ChannelSpeeds.saved(player.prefs, owner) == initial && ChannelSpeeds.global(player.context) == global

    fun toggle() {
        if (!active() || owner == null) return
        closed = true
        ChannelSpeeds.save(player.prefs, owner, if (hasOverride) null else player.playbackSpeed)
    }

    fun preview(speed: Float, pitch: Float, skip: Boolean) {
        if (!active()) return
        engine?.playbackParameters = PlaybackParameters(ChannelSpeeds.rounded(speed), ChannelSpeeds.rounded(pitch))
        engine?.skipSilenceEnabled = skip
    }

    fun cancel() {
        if (active()) {
            preview(initial ?: global, pitch, skip)
        }
        closed = true
    }

    fun commit(speed: Float, pitch: Float, skip: Boolean, remember: Boolean): Boolean {
        if (!active()) return false
        closed = true
        val rounded = ChannelSpeeds.rounded(speed)
        val scoped = owner != null && (remember || hasOverride)
        if (owner != null && scoped) ChannelSpeeds.save(player.prefs, owner, if (remember) rounded else null)
        PlayerHelper.savePlaybackParametersToPrefs(player, if (scoped) global else rounded, ChannelSpeeds.rounded(pitch), skip)
        engine?.playbackParameters = PlaybackParameters(if (scoped && !remember) global else rounded, ChannelSpeeds.rounded(pitch))
        engine?.skipSilenceEnabled = skip
        return true
    }
}
