package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.music.model.MusicPage
import com.lladlam.melox.core.music.model.MusicPlaylistSummary

interface PlaylistCategoryReader {
    suspend fun categories(): Map<String, Long>
    suspend fun categoryPlaylists(id: Long): List<MusicPlaylistSummary>
}

/** Optional page-based public discovery. A null category requests recommendations. */
interface PagedPlaylistDiscovery : PlaylistCategoryReader {
    suspend fun discoveryPlaylistPage(id: Long?, page: Int): MusicPage<MusicPlaylistSummary>
}
