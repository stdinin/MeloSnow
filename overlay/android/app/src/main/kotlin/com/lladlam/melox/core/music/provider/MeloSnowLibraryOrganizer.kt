package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicAlbumSummary
import com.lladlam.melox.core.music.model.MusicArtistSummary
import com.lladlam.melox.core.music.model.MusicPlaylistSummary
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.SourceId
import com.lladlam.melox.core.music.model.rank
import java.text.Collator
import java.util.Locale
import kotlin.math.abs

/** Unified sort order for multi-platform library browsing. */
enum class MeloSnowLibrarySort(val label: String) {
    Default("默认"),
    TitleAsc("名称 A-Z"),
    TitleDesc("名称 Z-A"),
    TrackCountDesc("曲目最多"),
    SourceGrouped("按平台分组"),
}

/** Source filter for unified library browsing (all, local-imported, or specific platform). */
sealed interface MeloSnowLibrarySourceFilter {
    data object All : MeloSnowLibrarySourceFilter
    data object LocalImported : MeloSnowLibrarySourceFilter
    data class Platform(val sourceId: SourceId) : MeloSnowLibrarySourceFilter
}

/** Per-item state inside an import session (supports single, batch, progress, and failure retry). */
enum class MeloSnowImportItemState {
    Pending,
    Imported,
    Failed,
}

data class MeloSnowImportBatchSummary(
    val total: Int,
    val completed: Int,
    val succeeded: Int,
    val failedIds: Set<MusicResourceId>,
) {
    val progressFraction: Float
        get() = if (total <= 0) 0f else (completed.toFloat() / total.toFloat()).coerceIn(0f, 1f)

    val hasFailures: Boolean
        get() = failedIds.isNotEmpty()
}

/**
 * Pure, platform-agnostic organizer for MeloSnow's unified music library:
 * - Cross-platform song identity matching & duplicate removal (preserving distinct versions & higher quality)
 * - Unified search, source filtering, and sorting across songs, playlists, albums, and artists
 * - Single/batch import status & failed-item retry planning without touching remote platform libraries
 */
internal object MeloSnowLibraryOrganizer {
    private const val DurationToleranceMs = 10_000L

    private fun normalizeSearch(value: String): String = value
        .trim()
        .lowercase(Locale.ROOT)
        .replace('\u3000', ' ')
        .replace(Regex("\\s+"), " ")

    internal fun matchesQuery(query: String, vararg fields: String?): Boolean {
        val needle = normalizeSearch(query)
        if (needle.isEmpty()) return true
        val tokens = needle.split(' ').filter(String::isNotBlank)
        val haystack = fields.asSequence()
            .mapNotNull { it?.takeIf(String::isNotBlank) }
            .joinToString(" ")
            .let(::normalizeSearch)
        if (haystack.isEmpty()) return false
        return tokens.all { token -> haystack.contains(token) }
    }

    private fun qualityRank(track: MusicTrack): Int =
        (track.bestQuality ?: AudioQualityTier.Standard).rank()

    /**
     * Checks whether two tracks represent the same logical recording across platforms.
     * Distinct versions (Studio / Live / Remix / DJ / Instrumental / Cover / Acoustic),
     * conflicting ISRCs, or >10s duration differences remain separate favorites.
     */
    fun isSameLogicalSong(left: MusicTrack, right: MusicTrack): Boolean {
        if (left.id == right.id) return true
        if (favoriteRecordingConflict(left, right)) return false
        if (TrackAggregation.keyOf(left) != TrackAggregation.keyOf(right)) return false
        val d1 = left.durationMs?.takeIf { it > 0L }
        val d2 = right.durationMs?.takeIf { it > 0L }
        return d1 == null || d2 == null || abs(d1 - d2) <= DurationToleranceMs
    }

    /**
     * Deduplicates cross-platform tracks while preserving order and upgrading to
     * higher-quality copies when an identical recording appears across multiple platforms.
     */
    fun deduplicateCrossPlatformTracks(tracks: List<MusicTrack>): List<MusicTrack> {
        val result = mutableListOf<MusicTrack>()
        for (track in tracks) {
            val existingIndex = result.indexOfFirst { isSameLogicalSong(it, track) }
            if (existingIndex < 0) {
                result += track
            } else if (qualityRank(track) > qualityRank(result[existingIndex])) {
                result[existingIndex] = track
            }
        }
        return result
    }

    fun organizeTracks(
        tracks: List<MusicTrack>,
        query: String = "",
        sourceFilter: MeloSnowLibrarySourceFilter = MeloSnowLibrarySourceFilter.All,
        sort: MeloSnowLibrarySort = MeloSnowLibrarySort.Default,
        deduplicate: Boolean = false,
    ): List<MusicTrack> {
        val base = if (deduplicate) deduplicateCrossPlatformTracks(tracks) else tracks
        val filtered = base.filter { track ->
            val matchesSource = when (sourceFilter) {
                MeloSnowLibrarySourceFilter.All -> true
                MeloSnowLibrarySourceFilter.LocalImported -> track.id.sourceId.builtIn == MusicSource.Local
                is MeloSnowLibrarySourceFilter.Platform -> track.id.sourceId == sourceFilter.sourceId
            }
            matchesSource && matchesQuery(
                query,
                track.title,
                track.artistText,
                track.album?.name,
                track.id.sourceId.displayName,
            )
        }
        val collator = Collator.getInstance(Locale.CHINA)
        return when (sort) {
            MeloSnowLibrarySort.Default,
            MeloSnowLibrarySort.TrackCountDesc -> filtered
            MeloSnowLibrarySort.TitleAsc -> filtered.sortedWith(compareBy(collator) { it.title })
            MeloSnowLibrarySort.TitleDesc -> filtered.sortedWith(compareByDescending(collator) { it.title })
            MeloSnowLibrarySort.SourceGrouped -> filtered.sortedWith(
                compareBy<MusicTrack> { it.id.sourceId.displayName }.thenBy(collator) { it.title },
            )
        }
    }

    fun organizePlaylists(
        playlists: List<MusicPlaylistSummary>,
        query: String = "",
        sourceFilter: MeloSnowLibrarySourceFilter = MeloSnowLibrarySourceFilter.All,
        sort: MeloSnowLibrarySort = MeloSnowLibrarySort.Default,
    ): List<MusicPlaylistSummary> {
        val filtered = playlists.filter { row ->
            val isImported = ImportedPlaylists.owns(row)
            val matchesSource = when (sourceFilter) {
                MeloSnowLibrarySourceFilter.All -> true
                MeloSnowLibrarySourceFilter.LocalImported -> isImported
                is MeloSnowLibrarySourceFilter.Platform ->
                    row.id.sourceId == sourceFilter.sourceId ||
                        (isImported && row.creatorName?.startsWith(sourceFilter.sourceId.displayName) == true)
            }
            matchesSource && matchesQuery(
                query,
                row.title,
                row.creatorName,
                row.description,
                row.id.sourceId.displayName,
            )
        }
        val collator = Collator.getInstance(Locale.CHINA)
        return when (sort) {
            MeloSnowLibrarySort.Default -> filtered
            MeloSnowLibrarySort.TitleAsc -> filtered.sortedWith(compareBy(collator) { it.title })
            MeloSnowLibrarySort.TitleDesc -> filtered.sortedWith(compareByDescending(collator) { it.title })
            MeloSnowLibrarySort.TrackCountDesc -> filtered.sortedByDescending { it.trackCount ?: -1 }
            MeloSnowLibrarySort.SourceGrouped -> filtered.sortedWith(
                compareBy<MusicPlaylistSummary> {
                    if (ImportedPlaylists.owns(it)) it.creatorName?.substringBefore(" · ").orEmpty()
                    else it.id.sourceId.displayName
                }.thenBy(collator) { it.title },
            )
        }
    }

    fun organizeAlbums(
        albums: List<MusicAlbumSummary>,
        query: String = "",
        sourceFilter: MeloSnowLibrarySourceFilter = MeloSnowLibrarySourceFilter.All,
        sort: MeloSnowLibrarySort = MeloSnowLibrarySort.Default,
    ): List<MusicAlbumSummary> {
        val filtered = albums.distinctBy { it.id }.filter { album ->
            val matchesSource = when (sourceFilter) {
                MeloSnowLibrarySourceFilter.All,
                MeloSnowLibrarySourceFilter.LocalImported -> true
                is MeloSnowLibrarySourceFilter.Platform -> album.id.sourceId == sourceFilter.sourceId
            }
            matchesSource && matchesQuery(
                query,
                album.title,
                album.artists.joinToString(" / ") { it.name },
                album.id.sourceId.displayName,
            )
        }
        val collator = Collator.getInstance(Locale.CHINA)
        return when (sort) {
            MeloSnowLibrarySort.Default -> filtered
            MeloSnowLibrarySort.TitleAsc -> filtered.sortedWith(compareBy(collator) { it.title })
            MeloSnowLibrarySort.TitleDesc -> filtered.sortedWith(compareByDescending(collator) { it.title })
            MeloSnowLibrarySort.TrackCountDesc -> filtered.sortedByDescending { it.trackCount ?: -1L }
            MeloSnowLibrarySort.SourceGrouped -> filtered.sortedWith(
                compareBy<MusicAlbumSummary> { it.id.sourceId.displayName }.thenBy(collator) { it.title },
            )
        }
    }

    fun organizeArtists(
        artists: List<MusicArtistSummary>,
        query: String = "",
        sourceFilter: MeloSnowLibrarySourceFilter = MeloSnowLibrarySourceFilter.All,
        sort: MeloSnowLibrarySort = MeloSnowLibrarySort.Default,
    ): List<MusicArtistSummary> {
        val filtered = artists.distinctBy { it.id }.filter { artist ->
            val matchesSource = when (sourceFilter) {
                MeloSnowLibrarySourceFilter.All,
                MeloSnowLibrarySourceFilter.LocalImported -> true
                is MeloSnowLibrarySourceFilter.Platform -> artist.id.sourceId == sourceFilter.sourceId
            }
            matchesSource && matchesQuery(
                query,
                artist.name,
                artist.description,
                artist.id.sourceId.displayName,
            )
        }
        val collator = Collator.getInstance(Locale.CHINA)
        return when (sort) {
            MeloSnowLibrarySort.Default -> filtered
            MeloSnowLibrarySort.TitleAsc -> filtered.sortedWith(compareBy(collator) { it.name })
            MeloSnowLibrarySort.TitleDesc -> filtered.sortedWith(compareByDescending(collator) { it.name })
            MeloSnowLibrarySort.TrackCountDesc -> filtered.sortedByDescending { it.songCount ?: -1L }
            MeloSnowLibrarySort.SourceGrouped -> filtered.sortedWith(
                compareBy<MusicArtistSummary> { it.id.sourceId.displayName }.thenBy(collator) { it.name },
            )
        }
    }

    /** Formats a clear status badge for a playlist row inside PlaylistMigrationScreen. */
    fun importRowSubtitle(
        trackCount: Int?,
        isImported: Boolean,
        isPending: Boolean,
        isFailed: Boolean,
    ): String {
        val parts = mutableListOf<String>()
        if (trackCount != null && trackCount >= 0) parts += "$trackCount 首歌曲"
        when {
            isFailed -> parts += "上次导入失败 · 可重试"
            isPending -> parts += "上次未完成"
            isImported -> parts += "已导入本机"
        }
        return parts.joinToString(" · ")
    }

    /** Computes batch import progress and failed IDs for single-tap retry. */
    fun summarizeImportBatch(
        plannedIds: List<MusicResourceId>,
        succeededIds: Set<MusicResourceId>,
        failedIds: Set<MusicResourceId>,
    ): MeloSnowImportBatchSummary {
        val plannedSet = plannedIds.toSet()
        val ok = succeededIds.intersect(plannedSet)
        val fail = failedIds.intersect(plannedSet) - ok
        return MeloSnowImportBatchSummary(
            total = plannedSet.size,
            completed = ok.size + fail.size,
            succeeded = ok.size,
            failedIds = fail,
        )
    }
}
