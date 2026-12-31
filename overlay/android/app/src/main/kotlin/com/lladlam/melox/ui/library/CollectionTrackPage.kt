package com.lladlam.melox.ui.library

import com.lladlam.melox.core.library.NeteasePlaylistDetail
import com.lladlam.melox.core.model.SearchSong

internal data class CollectionTrackPage(
    val detail: NeteasePlaylistDetail,
    val total: Long?,
    val hasMore: Boolean?,
    val preservesRepeatedTracks: Boolean,
) {
    fun appendTo(previous: List<SearchSong>): List<SearchSong> {
        val tracks = previous + detail.songs
        return if (preservesRepeatedTracks) tracks else tracks.distinctBy { it.id }
    }

    fun canLoadMore(page: Int, pageSize: Int): Boolean =
        page < 100 && detail.songs.isNotEmpty() &&
            (hasMore ?: (total?.let { page.toLong() * pageSize < it } ?: (detail.songs.size >= pageSize)))
}
