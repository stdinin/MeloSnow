package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.SourceId
import java.util.Locale

// Adapted from lx-music-mobile c7ea485 (Apache-2.0), src/store/search/music/action.ts
// and src/utils/common.ts. Keep each source's ID and preserve provider order for ties.
private val searchWhitespace = Regex("[\\s\\p{Z}]+")

private fun searchText(text: String) = text.take(512).trim().lowercase(Locale.ROOT)
    .replace(searchWhitespace, " ").take(192)

private fun similarity(query: String, candidate: String): Double {
    if (query.isEmpty() || candidate.isEmpty()) return 0.0
    if (query == candidate) return 1.0
    val distances = IntArray(query.length + 1) { it }
    for ((i, char) in candidate.withIndex()) {
        var diagonal = distances[0]
        distances[0] = i + 1
        for (j in 1..query.length) {
            val previous = distances[j]
            distances[j] = minOf(previous + 1, distances[j - 1] + 1,
                diagonal + if (query[j - 1] == char) 0 else 1)
            diagonal = previous
        }
    }
    return 1.0 - distances.last().toDouble() / maxOf(query.length, candidate.length)
}

private data class SearchRank(val track: MusicTrack, val score: Double, val sourceRank: Int)

internal fun lxSearchOrder(keyword: String, tracks: List<MusicTrack>): List<MusicTrack> {
    val query = searchText(keyword)
    val unique = tracks.distinctBy { it.id }
    if (query.isEmpty() || unique.map { it.id.sourceId }.distinct().size < 2) return unique
    val ranks = mutableMapOf<SourceId, Int>()
    return unique.map { track ->
        val title = searchText(track.title)
        val singer = searchText(track.artists.joinToString(" ") { it.name })
        val score = if (title == query) 1.0 else maxOf(
            similarity(query, "$title $singer".trim().take(384)),
            similarity(query, "$singer $title".trim().take(384)),
        )
        val rank = ranks.getOrDefault(track.id.sourceId, 0)
        ranks[track.id.sourceId] = rank + 1
        SearchRank(track, score, rank)
    }.sortedWith(compareByDescending<SearchRank> { it.score }.thenBy { it.sourceRank }).map { it.track }
}
