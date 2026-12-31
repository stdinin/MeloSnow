package com.lladlam.melox.ui.library

import com.lladlam.melox.core.library.NeteasePlaylistDetail
import com.lladlam.melox.core.library.NeteasePlaylistSummary
import com.lladlam.melox.core.model.SearchSong
import org.junit.Assert.*
import org.junit.Test

class CollectionTrackPageTest {
    private val summary = NeteasePlaylistSummary(id = 12, name = "Fixture", coverUrl = null,
        trackCount = 5, creatorName = "")
    private fun track(id: Long) = SearchSong(id = id, name = "Fixture", artists = "", album = "", artworkUrl = null)
    private fun page(
        vararg ids: Long,
        total: Long? = null,
        hasMore: Boolean? = null,
        repeats: Boolean = false,
    ) = CollectionTrackPage(NeteasePlaylistDetail(summary, ids.map(::track)), total, hasMore, repeats)

    @Test fun publicPlaylistKeepsRepeatedTracksButArtistResultsAreDistinct() {
        val previous = listOf(track(1), track(2))
        assertEquals(listOf(1L, 2L, 2L, 3L), page(2, 3, repeats = true).appendTo(previous).map { it.id })
        assertEquals(listOf(1L, 2L, 3L), page(2, 3).appendTo(previous).map { it.id })
    }

    @Test fun usesProviderContinuationAndStopsAtTheEnd() {
        assertTrue(page(1, hasMore = true).canLoadMore(1, 2))
        assertFalse(page(1, 2, total = 8, hasMore = false).canLoadMore(1, 2))
        assertTrue(page(1, 2, total = 3).canLoadMore(1, 2))
        assertFalse(page(3, total = 3).canLoadMore(2, 2))
        assertFalse(page(hasMore = true).canLoadMore(1, 2))
    }
}
