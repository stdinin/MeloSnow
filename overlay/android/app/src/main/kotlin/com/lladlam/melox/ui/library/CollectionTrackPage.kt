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
        return if (preservesRepeatedTracks) tracks else tracks.distinctBy { it.providerTrack?.id ?: it.id }
    }

    /** First page of a collection: artist results drop repeated tracks even within one page. */
    fun initialSongs(): List<SearchSong> = appendTo(emptyList())

    /**
     * Appends this page onto [previous]. Without a server total the summary track count is
     * only "what has loaded so far", so it must never fall back to a single page size.
     */
    fun mergeInto(previous: NeteasePlaylistDetail): NeteasePlaylistDetail {
        val merged = appendTo(previous.songs)
        val summary = if (total == null) {
            detail.summary.copy(trackCount = maxOf(previous.summary.trackCount, merged.size))
        } else {
            detail.summary
        }
        return detail.copy(summary = summary, songs = merged)
    }

    fun canLoadMore(page: Int, pageSize: Int): Boolean =
        page < 100 && detail.songs.isNotEmpty() &&
            (hasMore ?: (total?.let { page.toLong() * pageSize < it } ?: (detail.songs.size >= pageSize)))
}
