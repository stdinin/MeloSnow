package com.lladlam.melox.ui.library

import com.lladlam.melox.core.library.NeteasePlaylistDetail
import com.lladlam.melox.core.library.NeteasePlaylistSummary
import com.lladlam.melox.core.model.SearchSong
import com.lladlam.melox.core.music.model.MusicAlbumRef
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import org.junit.Assert.*
import org.junit.Test

class CollectionTrackPageTest {
    private val summary = NeteasePlaylistSummary(id = 12, name = "Fixture", coverUrl = null,
        trackCount = 5, creatorName = "")
    private fun track(id: Long) = SearchSong(id = id, name = "Fixture", artists = "", album = "", artworkUrl = null)
    private fun providerSong(fallbackId: Long, rawId: String, title: String) = SearchSong(
        id = fallbackId,
        name = title,
        artists = "周杰伦",
        album = "范特西",
        artworkUrl = null,
        providerTrack = MusicTrack(
            id = MusicResourceId(MusicSource.Kugou, rawId),
            title = title,
            artists = listOf(MusicArtistRef(name = "周杰伦")),
            album = MusicAlbumRef(name = "范特西"),
        ),
    )
    private fun page(
        vararg ids: Long,
        total: Long? = null,
        hasMore: Boolean? = null,
        repeats: Boolean = false,
        trackCount: Int = 5,
    ) = CollectionTrackPage(NeteasePlaylistDetail(summary.copy(trackCount = trackCount), ids.map(::track)), total, hasMore, repeats)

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

    @Test fun firstPageDeduplicatesArtistTracksButKeepsPlaylistOrder() {
        // 艺术家首页：同一页内重复的曲目也必须去重，否则首屏就有重复行。
        assertEquals(listOf(1L, 2L, 3L), page(1, 2, 2, 3).initialSongs().map { it.id })
        // 公开歌单首页：重复曲目是合法条目，按服务端顺序原样保留。
        assertEquals(listOf(3L, 1L, 3L, 2L), page(3, 1, 3, 2, repeats = true).initialSongs().map { it.id })
        assertEquals(emptyList<SearchSong>(), page().initialSongs())
    }

    @Test fun mergeKeepsPlaylistRepeatsAndOrderAcrossPages() {
        val previous = NeteasePlaylistDetail(summary, listOf(track(1), track(2), track(1)))
        val merged = page(2, 1, 4, repeats = true).mergeInto(previous)
        assertEquals(listOf(1L, 2L, 1L, 2L, 1L, 4L), merged.songs.map { it.id })
        // 艺术家翻页：跨页同样去重。
        assertEquals(listOf(1L, 2L), page(2, 1, 2).mergeInto(NeteasePlaylistDetail(summary, listOf(track(1)))).songs.map { it.id })
    }

    @Test fun mergeWithoutTotalNeverShrinksTheTrackCount() {
        val previous = NeteasePlaylistDetail(summary.copy(trackCount = 120), (1L..50L).map(::track))
        // 无 total 的艺术家翻页：本页 summary 只知道自己的 3 条，不得把 Hero 的 120 覆盖成 3。
        val merged = page(51, 52, 53, trackCount = 3).mergeInto(previous)
        assertEquals(120, merged.summary.trackCount)
        assertEquals(53, merged.songs.size)
        // 已加载数超过原计数时跟随增长（无 total 时曲目数即「已加载条数」）。
        val grown = page(51, 52, trackCount = 2).mergeInto(
            NeteasePlaylistDetail(summary.copy(trackCount = 3), listOf(track(1), track(2), track(3))),
        )
        assertEquals(5, grown.summary.trackCount)
        assertEquals(5, grown.songs.size)
        // 有服务端 total 时以本页 summary 为准。
        val counted = page(51, 52, total = 200, trackCount = 200).mergeInto(previous)
        assertEquals(200, counted.summary.trackCount)
        assertEquals(52, counted.songs.size)
    }

    @Test fun artistFirstPageKeepsFirstOccurrenceInServerOrder() {
        // 非单调 ID：去重后必须保持服务端首次出现的相对顺序，而不是排序后的顺序。
        assertEquals(listOf(5L, 3L, 1L, 7L), page(5, 3, 5, 1, 3, 7).initialSongs().map { it.id })
        // 同 ID 重复时保留首次出现的那条，而不是最后一次出现的那条。
        val named = CollectionTrackPage(
            detail = NeteasePlaylistDetail(summary, listOf(
                track(5).copy(name = "5-first"), track(3).copy(name = "3-first"),
                track(5).copy(name = "5-dup"), track(3),
            )),
            total = null,
            hasMore = null,
            preservesRepeatedTracks = false,
        )
        assertEquals(listOf("5-first", "3-first"), named.initialSongs().map { it.name })
    }

    @Test fun artistDeduplicationUsesPlatformTrackIdWhenPresent() {
        // 不同平台曲目 ID 即使本地数值哈希碰巧相同，也不能被误去重；同平台 ID 必须跨页去重。
        val first = CollectionTrackPage(
            detail = NeteasePlaylistDetail(summary, listOf(
                providerSong(42L, "kg-hash-a", "晴天"),
                providerSong(42L, "kg-hash-b", "七里香"),
            )),
            total = null,
            hasMore = true,
            preservesRepeatedTracks = false,
        )
        val second = CollectionTrackPage(
            detail = NeteasePlaylistDetail(summary, listOf(
                providerSong(99L, "kg-hash-a", "晴天（重复）"),
                providerSong(42L, "kg-hash-c", "夜曲"),
            )),
            total = null,
            hasMore = false,
            preservesRepeatedTracks = false,
        )
        assertEquals(listOf("晴天", "七里香", "夜曲"), second.appendTo(first.initialSongs()).map { it.name })
    }

    @Test fun publicPlaylistKeepsRepeatedPlatformTracksInOrder() {
        // 公开歌单：同一平台曲目 ID（且同一 SearchSong.id）重复出现时每条都是合法条目，首页与翻页都按原顺序全部保留。
        val first = CollectionTrackPage(
            detail = NeteasePlaylistDetail(summary, listOf(
                providerSong(42L, "kg-hash-a", "晴天 #1"),
                providerSong(42L, "kg-hash-a", "晴天 #2"),
                providerSong(43L, "kg-hash-b", "七里香 #1"),
            )),
            total = null,
            hasMore = true,
            preservesRepeatedTracks = true,
        )
        assertEquals(listOf("晴天 #1", "晴天 #2", "七里香 #1"), first.initialSongs().map { it.name })
        val second = CollectionTrackPage(
            detail = NeteasePlaylistDetail(summary, listOf(
                providerSong(43L, "kg-hash-b", "七里香 #2"),
                providerSong(42L, "kg-hash-a", "晴天 #3"),
            )),
            total = null,
            hasMore = false,
            preservesRepeatedTracks = true,
        )
        val merged = second.mergeInto(NeteasePlaylistDetail(summary, first.initialSongs()))
        assertEquals(
            listOf("晴天 #1", "晴天 #2", "七里香 #1", "七里香 #2", "晴天 #3"),
            merged.songs.map { it.name },
        )
    }
}
