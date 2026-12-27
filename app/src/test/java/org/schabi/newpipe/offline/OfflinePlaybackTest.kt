// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.database.playlist.PlaylistStreamEntry
import org.schabi.newpipe.database.stream.model.StreamEntity
import org.schabi.newpipe.database.stream.model.StreamStateEntity
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.player.playqueue.SinglePlayQueue

class OfflinePlaybackTest {
    private val source = "https://www.youtube.com/watch?v=0123456789A"
    private val first = LocalVideo("content://media/video/1", source)
    private val second = LocalVideo("file:///storage/video%202.mp4", "https://example.org/2")
    private val library = OfflineIndex(listOf(first, second))
    private fun item(key: String) = StreamInfoItem(0, key, "video", StreamType.VIDEO_STREAM)
    private fun lookup(queue: SinglePlayQueue) = library.resolve(queue.item!!.url) { it.location }

    @Test
    fun singleAndSelectedPlaylistItemUseSameFileThenAdvance() {
        val single = SinglePlayQueue(item(first.location))
        val queue = SinglePlayQueue(listOf(item("missing"), item(source), item(second.location)), 1)
        assertEquals(first.location, lookup(single))
        assertEquals(lookup(single), lookup(queue))
        queue.offsetIndex(1)
        assertEquals(second.location, lookup(queue))
    }

    @Test
    fun matchesAliasesButNeverSubstringsOrOtherHosts() {
        assertEquals(first, library.resolve("https://youtu.be/0123456789A?t=120") { it })
        assertEquals(first, library.resolve("https://m.youtube.com/shorts/0123456789A") { it })
        assertNull(library.resolve(source + "B") { it })
        assertNull(library.resolve("https://example.org/watch?v=0123456789A") { it })
        assertNull(library.resolve("content://media/video/11") { it })
    }

    @Test
    fun staleDuplicateFallsBackOnlyForSourceKeys() {
        val missing = LocalVideo("content://media/video/3", source)
        val index = OfflineIndex(listOf(missing, first))
        assertEquals(first, index.resolve(source) { it.takeUnless { it == missing } })
        assertNull(index.resolve(missing.location) { it.takeUnless { it == missing } })
    }

    @Test
    fun remoteAndUnregisteredLocationsCannotReachOpener() {
        val index = OfflineIndex(listOf(LocalVideo("https://example.org/stream", source)))
        for (key in listOf(source, "file:///etc/hosts", "content://unknown/document/1")) {
            assertNull(index.resolve<String>(key) { error("must not open") })
        }
    }

    @Test
    fun unavailableItemsAreSkippedWithoutWrapping() {
        val queue = SinglePlayQueue(listOf(item(source), item("gone"), item("gone"), item(second.location)), 1)
        assertTrue(queue.skipUnavailable())
        assertTrue(queue.skipUnavailable())
        assertEquals(second.location, lookup(queue))
        assertFalse(queue.skipUnavailable())
        assertEquals(1, queue.index)
        assertFalse(SinglePlayQueue(item("gone")).skipUnavailable())
    }

    @Test
    fun localKeySurvivesPlaylistAndProgressRoundTrip() {
        val entity = StreamEntity(SinglePlayQueue(item(first.location)).item!!)
        val entry = PlaylistStreamEntry(entity, 16000L, 1L, 0)
        val queue = SinglePlayQueue(entry.toStreamInfoItem())
        val state = StreamStateEntity(entry.streamId, entry.progressMillis)
        assertTrue(state.isValid(120))
        assertFalse(state.isFinished(120))
        queue.setRecovery(0, state.progressMillis)
        assertEquals(16000L, queue.item!!.recoveryPosition)
        assertEquals(first.location, lookup(queue))
    }
}
