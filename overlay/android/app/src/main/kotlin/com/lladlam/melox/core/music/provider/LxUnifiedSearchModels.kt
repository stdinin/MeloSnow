package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.music.model.MusicAlbumSummary
import com.lladlam.melox.core.music.model.MusicArtistSummary
import com.lladlam.melox.core.music.model.MusicPage
import com.lladlam.melox.core.music.model.MusicPlaylistSummary
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.ProviderTrackMetadata
import com.lladlam.melox.core.music.model.SourceId
import com.lladlam.melox.core.music.model.lxRecordingCode
import com.lladlam.melox.core.network.LxMiguCatalog
import com.lladlam.melox.playback.LxTitleVersion
import com.lladlam.melox.playback.lxTitleIdentity
import java.util.Locale

/** Unified LX-style search categories across catalog providers. */
enum class LxUnifiedSearchType {
    Songs,
    Artists,
    Albums,
    Playlists,
}

/** Interfaces that an LX user JS music source script may or may not implement. */
enum class LxJsSourceInterface(val actionName: String) {
    Search("search"),
    MusicUrl("musicUrl"),
    Lyric("lyric"),
    Pic("pic"),
    Album("album"),
    Artist("artist"),
}

/**
 * Capability summary for a user-installed LX JS source script.
 *
 * Public search never assumes a JS script implements `search`, `lyric`, `pic`,
 * `album`, or `artist`; each interface must be explicitly declared by the script.
 */
data class LxJsSourceCapability(
    val scriptId: String,
    val displayName: String,
    val enabled: Boolean,
    val declaredPlatforms: Map<String, Set<String>>,
) {
    val supportedInterfaces: Set<LxJsSourceInterface>
        get() {
            val allActions = declaredPlatforms.values.flatten().toSet()
            return LxJsSourceInterface.entries.filterTo(linkedSetOf()) { it.actionName in allActions }
        }

    fun supports(iface: LxJsSourceInterface): Boolean = iface in supportedInterfaces

    fun supports(platform: String, iface: LxJsSourceInterface): Boolean =
        iface.actionName in declaredPlatforms[platform].orEmpty()

    /** Only enabled scripts that explicitly declare `search` can join search. */
    val canParticipateInSearch: Boolean
        get() = enabled && supports(LxJsSourceInterface.Search)

    val canParticipateInPlayback: Boolean
        get() = enabled && supports(LxJsSourceInterface.MusicUrl)
}

data class LxJsSourceExclusion(
    val scriptId: String,
    val displayName: String,
    val reason: String,
)

/**
 * Decoupled search source plan: public catalog providers remain independent of
 * playback-only JS scripts (such as Jiexiang, which declares only `musicUrl`).
 */
data class LxUnifiedSearchSourcePlan(
    val catalogSources: List<SourceId>,
    val excludedJsSources: List<LxJsSourceExclusion> = emptyList(),
)

/** Deduplication policy for multi-source song results. */
enum class LxUnifiedDeduplicationMode {
    /**
     * Default LX multi-source mode: removes exact `(sourceId, originalId)` and
     * same-source duplicate rows while preserving distinct platforms and
     * distinct recording versions (Original / Live / DJ / Remix / Instrumental).
     */
    PreservePerSource,

    /**
     * Collapses cross-platform identical recordings into a single primary row
     * while retaining all collapsed platform tracks in [LxUnifiedSongItem.alternates]
     * and keeping same-title different-version tracks distinct.
     */
    CollapseIdenticalRecording,
}

/** Version classification used to keep same-title different-version songs distinct. */
enum class LxSongVersion {
    Original,
    Live,
    Dj,
    Remix,
    Instrumental,
}

internal fun LxTitleVersion.toSongVersion(): LxSongVersion = when (this) {
    LxTitleVersion.Original -> LxSongVersion.Original
    LxTitleVersion.Live -> LxSongVersion.Live
    LxTitleVersion.Dj -> LxSongVersion.Dj
    LxTitleVersion.Remix -> LxSongVersion.Remix
    LxTitleVersion.Instrumental -> LxSongVersion.Instrumental
}

/** Unified song search result preserving original platform identity and raw metadata. */
data class LxUnifiedSongItem(
    val sourceId: SourceId,
    val platformCode: String?,
    val originalId: String,
    val title: String,
    val artists: List<String>,
    val artistText: String,
    val album: String?,
    val artworkUrl: String?,
    val durationMs: Long?,
    val rawMetadata: ProviderTrackMetadata,
    val track: MusicTrack,
    val version: LxSongVersion,
    val alternates: List<MusicTrack> = emptyList(),
) {
    companion object {
        fun fromTrack(track: MusicTrack, alternates: List<MusicTrack> = emptyList()): LxUnifiedSongItem {
            val names = track.artists.map { it.name.trim() }.filter(String::isNotBlank)
            val artistLabel = names.joinToString(" / ").ifBlank { track.artistText }
            return LxUnifiedSongItem(
                sourceId = track.id.sourceId,
                platformCode = lxPlatformCodeOf(track.id.sourceId),
                originalId = track.id.value,
                title = track.title,
                artists = names,
                artistText = artistLabel,
                album = track.album?.name?.takeIf(String::isNotBlank),
                artworkUrl = track.artworkUrl,
                durationMs = track.durationMs,
                rawMetadata = track.providerMetadata,
                track = track,
                version = lxTitleIdentity(track.title).version.toSongVersion(),
                alternates = alternates,
            )
        }
    }
}

data class LxUnifiedArtistItem(
    val sourceId: SourceId,
    val platformCode: String?,
    val originalId: String,
    val name: String,
    val artworkUrl: String?,
    val subtitle: String?,
    val raw: MusicArtistSummary,
) {
    companion object {
        fun fromSummary(summary: MusicArtistSummary): LxUnifiedArtistItem = LxUnifiedArtistItem(
            sourceId = summary.id.sourceId,
            platformCode = lxPlatformCodeOf(summary.id.sourceId),
            originalId = summary.id.value,
            name = summary.name,
            artworkUrl = summary.artworkUrl,
            subtitle = summary.description?.takeIf(String::isNotBlank),
            raw = summary,
        )
    }
}

data class LxUnifiedAlbumItem(
    val sourceId: SourceId,
    val platformCode: String?,
    val originalId: String,
    val title: String,
    val artists: List<String>,
    val artworkUrl: String?,
    val trackCount: Long?,
    val raw: MusicAlbumSummary,
) {
    companion object {
        fun fromSummary(summary: MusicAlbumSummary): LxUnifiedAlbumItem = LxUnifiedAlbumItem(
            sourceId = summary.id.sourceId,
            platformCode = lxPlatformCodeOf(summary.id.sourceId),
            originalId = summary.id.value,
            title = summary.title,
            artists = summary.artists.map { it.name.trim() }.filter(String::isNotBlank),
            artworkUrl = summary.artworkUrl,
            trackCount = summary.trackCount,
            raw = summary,
        )
    }
}

data class LxUnifiedPlaylistItem(
    val sourceId: SourceId,
    val platformCode: String?,
    val originalId: String,
    val title: String,
    val creator: String?,
    val artworkUrl: String?,
    val trackCount: Int?,
    val raw: MusicPlaylistSummary,
) {
    companion object {
        fun fromSummary(summary: MusicPlaylistSummary): LxUnifiedPlaylistItem = LxUnifiedPlaylistItem(
            sourceId = summary.id.sourceId,
            platformCode = lxPlatformCodeOf(summary.id.sourceId),
            originalId = summary.id.value,
            title = summary.title,
            creator = summary.creatorName?.takeIf(String::isNotBlank),
            artworkUrl = summary.artworkUrl,
            trackCount = summary.trackCount,
            raw = summary,
        )
    }
}

/** Opaque, query + category scoped pagination state mirroring LX Music's per-source `maxPages`. */
class LxUnifiedPagination internal constructor(
    internal val identity: Any,
    internal val type: LxUnifiedSearchType,
    internal val query: String,
    internal val sources: Set<SourceId>,
    internal val pageSize: Int,
    internal val generation: Long,
    internal val exhaustedAt: Map<SourceId, Int>,
    internal val seenItemKeysByPage: Map<Int, Set<String>> = emptyMap(),
) {
    /** Keys already emitted on pages strictly earlier than [page], avoiding cross-page duplicates while keeping back-navigation intact. */
    internal fun seenKeysBefore(page: Int): Set<String> {
        if (page <= 1 || seenItemKeysByPage.isEmpty()) return emptySet()
        val acc = HashSet<String>()
        seenItemKeysByPage.forEach { (p, keys) ->
            if (p < page) acc.addAll(keys)
        }
        return acc
    }
}

data class LxUnifiedPageResult<T>(
    val type: LxUnifiedSearchType,
    val query: String,
    val page: Int,
    val items: List<T>,
    val failures: List<UnifiedMusicService.SearchFailure> = emptyList(),
    val pages: Map<SourceId, MusicPage<*>> = emptyMap(),
    val hasMore: Boolean = false,
    val pagination: LxUnifiedPagination? = null,
    val pendingSources: Set<SourceId> = emptySet(),
    val isPartial: Boolean = false,
) {
    val allSourcesFailed: Boolean
        get() = !isPartial && items.isEmpty() && pages.isEmpty() && failures.isNotEmpty()
}

internal fun lxPlatformCodeOf(sourceId: SourceId): String? {
    if (sourceId == LxMiguCatalog.source) return "mg"
    return when (sourceId.builtIn) {
        MusicSource.Netease -> "wy"
        MusicSource.QQMusic -> "tx"
        MusicSource.Kuwo -> "kw"
        MusicSource.Kugou, MusicSource.KugouLite -> "kg"
        else -> null
    }
}

private val dedupPunctuation = Regex("[\\s\\p{Punct}·•，。！？、（）()\\[\\]【】]+")

private fun normalizeDedupText(value: String): String =
    value.lowercase(Locale.ROOT).replace(dedupPunctuation, "")

private fun normalizedArtistSignature(track: MusicTrack): String =
    track.artists
        .map { normalizeDedupText(it.name) }
        .filter { it.isNotBlank() && it != "未知歌手" }
        .sorted()
        .joinToString("|")

/**
 * Deduplicates and ranks unified song results while keeping same-title different-version
 * tracks (Original / Live / DJ / Remix / Instrumental / Acoustic / Cover / SpeedUp / Demo) distinct.
 */
internal fun lxDeduplicateAndRankSongs(
    keyword: String,
    tracks: List<MusicTrack>,
    mode: LxUnifiedDeduplicationMode = LxUnifiedDeduplicationMode.PreservePerSource,
): List<LxUnifiedSongItem> {
    if (tracks.isEmpty()) return emptyList()
    // Step 1: Remove exact (sourceId, id) duplicates and rank with multi-signal relevance ordering.
    val ranked = lxRelevanceOrder(keyword, tracks)

    // Step 2: Version-aware deduplication across all 9 search version classes.
    val kept = mutableListOf<MutableSongGroup>()
    for (track in ranked) {
        val detail = lxSearchVersionDetail(track.title)
        val artists = normalizedArtistSignature(track)
        val isrc = lxRecordingCode(track.isrc)
        val match = kept.firstOrNull { group ->
            isDuplicateRecording(
                group = group,
                candidate = track,
                baseTitle = detail.baseTitle,
                versionKind = detail.versionKind,
                versionLabel = detail.versionLabel,
                artistSignature = artists,
                isrc = isrc,
                mode = mode,
            )
        }
        if (match == null) {
            kept += MutableSongGroup(
                primary = track,
                baseTitle = detail.baseTitle,
                versionKind = detail.versionKind,
                versionLabel = detail.versionLabel,
                artistSignature = artists,
                isrc = isrc,
            )
        } else if (track.id != match.primary.id && match.alternates.none { it.id == track.id }) {
            match.alternates += track
        }
    }
    return kept.map { LxUnifiedSongItem.fromTrack(it.primary, it.alternates.toList()) }
}

private class MutableSongGroup(
    val primary: MusicTrack,
    val baseTitle: String,
    val versionKind: LxSearchVersionKind,
    val versionLabel: String,
    val artistSignature: String,
    val isrc: String?,
    val alternates: MutableList<MusicTrack> = mutableListOf(),
)

private fun isDuplicateRecording(
    group: MutableSongGroup,
    candidate: MusicTrack,
    baseTitle: String,
    versionKind: LxSearchVersionKind,
    versionLabel: String,
    artistSignature: String,
    isrc: String?,
    mode: LxUnifiedDeduplicationMode,
): Boolean {
    // Never merge tracks with different version semantics (Original / Live / DJ / Remix / Instrumental / Acoustic / Cover / SpeedUp / Demo).
    if (group.versionKind != versionKind) return false
    // Distinct sub-version labels (e.g. different remixers or live venues) remain separate.
    if (group.versionKind != LxSearchVersionKind.Original && group.versionLabel != versionLabel) return false
    // Conflicting recording codes always indicate distinct recordings.
    if (isrc != null && (group.isrc?.let { it != isrc } == true ||
        group.alternates.any { lxRecordingCode(it.isrc)?.let { code -> code != isrc } == true })) return false
    if (group.baseTitle.isBlank() || group.baseTitle != baseTitle) return false
    if (group.artistSignature.isBlank() || group.artistSignature != artistSignature) return false

    val sameSource = group.primary.id.sourceId == candidate.id.sourceId
    if (!sameSource && mode == LxUnifiedDeduplicationMode.PreservePerSource) return false

    // Duration guard: if both tracks report duration, require within 4 seconds to avoid merging
    // radio edit vs extended/acoustic/live variants without explicit title tags.
    val d1 = group.primary.durationMs?.takeIf { it > 0L }
    val d2 = candidate.durationMs?.takeIf { it > 0L }
    if (d1 != null && d2 != null && kotlin.math.abs(d1 - d2) > 4_000L) return false

    // An exact recording code is stronger evidence than release metadata.
    if (isrc != null && group.isrc == isrc) return true

    // Without that evidence keep uncertain recordings visible rather than hide
    // a different edit, re-recording, or live take with the same visible title.
    if (d1 == null || d2 == null) return false
    val firstAlbum = group.primary.album ?: return false
    val secondAlbum = candidate.album ?: return false
    val firstId = firstAlbum.id
    val secondId = secondAlbum.id
    if (firstId != null && secondId != null && firstId.sourceId == secondId.sourceId) {
        return firstId == secondId
    }
    val firstName = normalizeDedupText(firstAlbum.name)
    val secondName = normalizeDedupText(secondAlbum.name)
    return firstName.isNotBlank() && firstName != "未知专辑" && firstName == secondName
}
