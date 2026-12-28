package com.lladlam.melox.core.network

import com.lladlam.melox.core.music.model.MusicAlbumSummary
import com.lladlam.melox.core.music.model.MusicArtistSummary
import com.lladlam.melox.core.music.model.MusicPlaylistSummary

/** Deduplicate discovery/search results only; playlist members deliberately keep their positions. */
internal fun <T : Any> List<T>.distinctLxCatalogEntries(): List<T> = distinctBy { item ->
    when (item) {
        is MusicAlbumSummary -> item.id
        is MusicArtistSummary -> item.id
        is MusicPlaylistSummary -> item.id
        else -> item
    }
}
