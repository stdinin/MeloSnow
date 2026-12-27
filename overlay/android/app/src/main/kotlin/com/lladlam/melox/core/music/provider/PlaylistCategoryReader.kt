package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.music.model.MusicPlaylistSummary

interface PlaylistCategoryReader {
    suspend fun categories(): Map<String, Long>
    suspend fun categoryPlaylists(id: Long): List<MusicPlaylistSummary>
}
