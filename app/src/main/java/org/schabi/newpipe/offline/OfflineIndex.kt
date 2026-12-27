// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.offline

import java.net.URI

/** A direct selection pins the exact file. Legacy playlist links refer to the source. */
internal data class LocalVideo(val location: String, val source: String? = null)

internal class OfflineIndex(videosNewestFirst: List<LocalVideo>) {
    val videos = videosNewestFirst.filter {
        it.location.startsWith("content://") || it.location.startsWith("file:///")
    }.distinctBy { it.location }

    fun <T : Any> resolve(key: String, open: (LocalVideo) -> T?): T? {
        val direct = videos.find { it.location == key }
        if (direct != null) return open(direct)
        if (!key.startsWith("https://") && !key.startsWith("http://")) return null
        val identity = identity(key)
        return videos.firstNotNullOfOrNull {
            if (it.source != null && identity(it.source) == identity) open(it) else null
        }
    }

    // No service lookup or redirects. Never use titles, filenames or substring matches.
    private fun identity(url: String): String {
        val uri = runCatching { URI(url) }.getOrNull() ?: return url
        val host = uri.host?.lowercase()?.removePrefix("www.") ?: return url
        val path = uri.rawPath ?: return url
        val id = when (host) {
            "youtu.be" -> path.removePrefix("/")

            "youtube.com", "m.youtube.com", "music.youtube.com", "youtube-nocookie.com" ->
                when {
                    path == "/watch" -> uri.rawQuery?.split('&')?.firstOrNull { it.startsWith("v=") }?.drop(2)
                    path.substringBeforeLast('/') in listOf("/shorts", "/live", "/embed") -> path.substringAfterLast('/')
                    else -> null
                }

            else -> null
        }
        return if (id != null && id.matches(Regex("[A-Za-z0-9_-]{11}"))) "youtube:$id" else url.substringBefore('#')
    }
}
