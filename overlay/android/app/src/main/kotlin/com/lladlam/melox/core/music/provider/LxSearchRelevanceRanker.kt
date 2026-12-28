package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.SourceId
import com.lladlam.melox.playback.LxTitleVersion
import com.lladlam.melox.playback.lxTitleIdentity
import java.util.Locale

/** Fine-grained search version taxonomy protecting distinct recordings during dedup and ranking. */
enum class LxSearchVersionKind {
    Original,
    Live,
    Dj,
    Remix,
    Instrumental,
    Acoustic,
    Cover,
    SpeedUp,
    Demo,
}

internal data class LxSearchVersionDetail(
    val baseTitle: String,
    val legacyVersion: LxTitleVersion,
    val versionKind: LxSearchVersionKind,
    val versionLabel: String,
)

private val rankWhitespace = Regex("[\\s\\p{Z}]+")
private val rankPunctuation = Regex("[\\s\\p{Punct}·•，。！？、（）()\\[\\]【】《》“”‘’\"'\\-_]+")

private val djRegex = Regex("(?:^|[^a-z])dj(?:[^a-z]|$)|电音|舞曲|串烧", RegexOption.IGNORE_CASE)
private val remixRegex = Regex("remix|重混|混音版?|mashup|bootleg|rework", RegexOption.IGNORE_CASE)
private val liveRegex = Regex("(?:^|[^a-z])live(?:[^a-z]|$)|现场版?|演唱会|音乐节|巡演", RegexOption.IGNORE_CASE)
private val instRegex = Regex("instrumental|伴奏版?|纯音乐|off\\s*vocal|karaoke|消音|(?:^|[^a-z])inst\\.?(?:[^a-z]|$)", RegexOption.IGNORE_CASE)
private val acousticRegex = Regex("acoustic|unplugged|木吉他|不插电|钢琴版|吉他版|piano\\s*ver", RegexOption.IGNORE_CASE)
private val coverRegex = Regex("(?:^|[^a-z])cover(?:[^a-z]|$)|翻唱|女生版|男生版|烟嗓版", RegexOption.IGNORE_CASE)
private val speedUpRegex = Regex("speed\\s*up|sped\\s*up|加速版?|nightcore|slowed|降调|升调|0\\.[789]x|1\\.[123]x", RegexOption.IGNORE_CASE)
private val demoRegex = Regex("(?:^|[^a-z])demo(?:[^a-z]|$)|小样", RegexOption.IGNORE_CASE)

private val stripVersionClauseRegex = Regex(
    "(?i)[（(【\\[]?\\s*(?:dj(?:\\s+version|\\s*版)?|[^）)】\\]]*remix|live|现场版?|演唱会版?|音乐节版?|instrumental|伴奏版?|纯音乐|off\\s*vocal|karaoke|inst\\.?|消音|acoustic|unplugged|木吉他版?|不插电版?|钢琴版|吉他版|cover|翻唱版?|女生版|男生版|烟嗓版|speed\\s*up|sped\\s*up|加速版?|nightcore|slowed|降调版?|升调版?|demo|小样)\\s*[）)】\\]]?",
)

internal fun normalizeSearchField(text: String): String =
    text.take(512).trim().lowercase(Locale.ROOT).replace(rankWhitespace, " ").take(192)

internal fun normalizeSearchCompact(text: String): String =
    text.take(512).lowercase(Locale.ROOT).replace(rankPunctuation, "").take(192)

internal fun tokenizeSearchQuery(query: String): List<String> =
    normalizeSearchField(query)
        .split(Regex("[\\s\\-/|,，、]+"))
        .map { normalizeSearchCompact(it) }
        .filter { it.isNotEmpty() }
        .distinct()

/** Classifies a track title into fine-grained search versions while keeping [lxTitleIdentity] parity. */
internal fun lxSearchVersionDetail(title: String): LxSearchVersionDetail {
    val legacy = lxTitleIdentity(title)
    val kind = when {
        legacy.version == LxTitleVersion.Dj || djRegex.containsMatchIn(title) -> LxSearchVersionKind.Dj
        legacy.version == LxTitleVersion.Remix || remixRegex.containsMatchIn(title) -> LxSearchVersionKind.Remix
        legacy.version == LxTitleVersion.Live || liveRegex.containsMatchIn(title) -> LxSearchVersionKind.Live
        legacy.version == LxTitleVersion.Instrumental || instRegex.containsMatchIn(title) -> LxSearchVersionKind.Instrumental
        acousticRegex.containsMatchIn(title) -> LxSearchVersionKind.Acoustic
        coverRegex.containsMatchIn(title) -> LxSearchVersionKind.Cover
        speedUpRegex.containsMatchIn(title) -> LxSearchVersionKind.SpeedUp
        demoRegex.containsMatchIn(title) -> LxSearchVersionKind.Demo
        else -> LxSearchVersionKind.Original
    }
    val base = if (legacy.version != LxTitleVersion.Original) {
        legacy.baseTitle
    } else if (kind != LxSearchVersionKind.Original) {
        normalizeSearchCompact(title.replace(stripVersionClauseRegex, "")).ifBlank { legacy.baseTitle }
    } else {
        legacy.baseTitle
    }
    val label = if (legacy.version != LxTitleVersion.Original) {
        legacy.versionLabel
    } else if (kind != LxSearchVersionKind.Original) {
        normalizeSearchCompact(title).removePrefix(base).ifBlank { kind.name.lowercase(Locale.ROOT) }
    } else {
        ""
    }
    return LxSearchVersionDetail(
        baseTitle = base,
        legacyVersion = legacy.version,
        versionKind = kind,
        versionLabel = label,
    )
}

/** Detects whether the user's query explicitly requests a specific recording version. */
internal fun detectQueryVersionIntent(query: String): LxSearchVersionKind? = when {
    djRegex.containsMatchIn(query) -> LxSearchVersionKind.Dj
    remixRegex.containsMatchIn(query) -> LxSearchVersionKind.Remix
    liveRegex.containsMatchIn(query) -> LxSearchVersionKind.Live
    instRegex.containsMatchIn(query) -> LxSearchVersionKind.Instrumental
    acousticRegex.containsMatchIn(query) -> LxSearchVersionKind.Acoustic
    coverRegex.containsMatchIn(query) -> LxSearchVersionKind.Cover
    speedUpRegex.containsMatchIn(query) -> LxSearchVersionKind.SpeedUp
    demoRegex.containsMatchIn(query) -> LxSearchVersionKind.Demo
    else -> null
}

private fun levenshteinSimilarity(query: String, candidate: String): Double {
    if (query.isEmpty() || candidate.isEmpty()) return 0.0
    if (query == candidate) return 1.0
    val distances = IntArray(query.length + 1) { it }
    for ((i, char) in candidate.withIndex()) {
        var diagonal = distances[0]
        distances[0] = i + 1
        for (j in 1..query.length) {
            val previous = distances[j]
            distances[j] = minOf(
                previous + 1,
                distances[j - 1] + 1,
                diagonal + if (query[j - 1] == char) 0 else 1,
            )
            diagonal = previous
        }
    }
    return 1.0 - distances.last().toDouble() / maxOf(query.length, candidate.length)
}

private data class ScoredTrack(
    val track: MusicTrack,
    val score: Double,
    val sourceRank: Int,
    val originalIndex: Int,
)

/**
 * Multi-signal relevance ranking across title, artist, album, version intent, multi-platform
 * consensus, and original provider rank.
 *
 * Preserves every platform's original track ID and deterministic ordering on ties.
 */
internal fun lxRelevanceOrder(keyword: String, tracks: List<MusicTrack>): List<MusicTrack> {
    val unique = tracks.distinctBy { it.id }
    val normalizedQuery = normalizeSearchField(keyword)
    val compactQuery = normalizeSearchCompact(keyword)
    if (compactQuery.isEmpty() || unique.size <= 1) return unique

    val queryTokens = tokenizeSearchQuery(keyword)
    val queryIntent = detectQueryVersionIntent(keyword)
    val cleanQueryForTitle = if (queryIntent != null) {
        normalizeSearchCompact(keyword.replace(stripVersionClauseRegex, "")).ifBlank { compactQuery }
    } else {
        compactQuery
    }

    // Precompute multi-platform consensus: how many distinct platforms returned the same recording.
    val details = unique.map { lxSearchVersionDetail(it.title) }
    val consensusSources = HashMap<String, MutableSet<SourceId>>(unique.size)
    unique.forEachIndexed { idx, track ->
        val detail = details[idx]
        val artistKey = track.artists
            .map { normalizeSearchCompact(it.name) }
            .filter { it.isNotBlank() && it != "未知歌手" }
            .sorted()
            .joinToString("|")
        if (detail.baseTitle.isNotBlank() && artistKey.isNotBlank()) {
            val key = "${detail.baseTitle}#$artistKey#${detail.versionKind.name}"
            consensusSources.getOrPut(key) { HashSet() }.add(track.id.sourceId)
        }
    }

    val sourceRankCounters = HashMap<SourceId, Int>()
    return unique.mapIndexed { idx, track ->
        val detail = details[idx]
        val sourceRank = sourceRankCounters.getOrDefault(track.id.sourceId, 0)
        sourceRankCounters[track.id.sourceId] = sourceRank + 1

        val fullTitleCompact = normalizeSearchCompact(track.title)
        val baseTitleCompact = detail.baseTitle.ifBlank { fullTitleCompact }
        val artistNames = track.artists.map { normalizeSearchCompact(it.name) }.filter { it.isNotBlank() && it != "未知歌手" }
        val artistCombined = artistNames.joinToString("")
        val albumCompact = normalizeSearchCompact(track.album?.name.orEmpty())

        var score = 0.0

        // 1. Title relevance
        val titleScore = when {
            fullTitleCompact == compactQuery -> 110.0
            baseTitleCompact == cleanQueryForTitle -> 102.0
            baseTitleCompact.startsWith(cleanQueryForTitle) -> 68.0
            fullTitleCompact.contains(cleanQueryForTitle) -> 46.0
            cleanQueryForTitle.length >= 2 && cleanQueryForTitle.contains(baseTitleCompact) && baseTitleCompact.length >= 2 -> 38.0
            else -> 0.0
        }
        score += titleScore

        // 2. Artist relevance
        val exactArtist = artistNames.any { it == compactQuery || it == cleanQueryForTitle }
        val partialArtist = !exactArtist && (
            artistNames.any { it.contains(cleanQueryForTitle) || (cleanQueryForTitle.length >= 2 && cleanQueryForTitle.contains(it)) } ||
                (artistCombined.isNotEmpty() && artistCombined.contains(cleanQueryForTitle))
            )
        val artistScore = when {
            exactArtist -> 82.0
            partialArtist -> 34.0
            else -> 0.0
        }
        score += artistScore

        // 3. Album relevance (fixes album-name queries like "叶惠美" or "1989")
        val albumScore = when {
            albumCompact.isEmpty() -> 0.0
            albumCompact == compactQuery || albumCompact == cleanQueryForTitle -> 68.0
            albumCompact.startsWith(cleanQueryForTitle) -> 42.0
            albumCompact.contains(cleanQueryForTitle) -> 28.0
            else -> 0.0
        }
        score += albumScore

        // 4. Multi-token query synergy (e.g. "周杰伦 晴天" or "周杰伦 叶惠美 晴天 演唱会")
        if (queryTokens.size >= 2) {
            var titleHits = 0
            var artistHits = 0
            var albumHits = 0
            var anyHits = 0
            for (token in queryTokens) {
                val hitTitle = fullTitleCompact.contains(token) || baseTitleCompact.contains(token)
                val hitArtist = artistNames.any { it.contains(token) } || artistCombined.contains(token)
                val hitAlbum = albumCompact.isNotEmpty() && albumCompact.contains(token)
                if (hitTitle) titleHits++
                if (hitArtist) artistHits++
                if (hitAlbum) albumHits++
                if (hitTitle || hitArtist || hitAlbum) anyHits++
            }
            val coverage = anyHits.toDouble() / queryTokens.size.toDouble()
            score += coverage * 65.0
            // Strong synergy when query specifies BOTH song title and artist
            if (titleHits > 0 && artistHits > 0) score += 48.0
            if (titleHits > 0 && albumHits > 0) score += 20.0
        }

        // 5. Fallback string similarity (LX Music compatible)
        val titleField = normalizeSearchField(track.title)
        val artistField = normalizeSearchField(track.artists.joinToString(" ") { it.name })
        val sim = maxOf(
            levenshteinSimilarity(normalizedQuery, "$titleField $artistField".trim().take(256)),
            levenshteinSimilarity(normalizedQuery, "$artistField $titleField".trim().take(256)),
            levenshteinSimilarity(normalizedQuery, titleField),
        )
        score += sim * 22.0

        // 6. Version intent awareness
        val hasDirectRelevance = titleScore > 0.0 || artistScore > 0.0 || albumScore > 0.0 || score >= 30.0
        if (hasDirectRelevance) {
            if (queryIntent != null) {
                if (detail.versionKind == queryIntent) score += 48.0
                else if (detail.versionKind == LxSearchVersionKind.Original) score += 6.0
            } else {
                // Default query without version modifier: prefer Studio Original over Live/DJ/Remix/Inst/Cover/SpeedUp
                score += when (detail.versionKind) {
                    LxSearchVersionKind.Original -> 24.0
                    LxSearchVersionKind.Live -> 4.0
                    LxSearchVersionKind.Acoustic -> 3.0
                    LxSearchVersionKind.Remix, LxSearchVersionKind.Dj -> 0.0
                    LxSearchVersionKind.Cover, LxSearchVersionKind.SpeedUp, LxSearchVersionKind.Demo -> -4.0
                    LxSearchVersionKind.Instrumental -> -8.0
                }
            }
        }

        // 7. Multi-platform consensus boost (canonical recordings confirmed by multiple platforms)
        val artistKey = artistNames.sorted().joinToString("|")
        if (hasDirectRelevance && detail.baseTitle.isNotBlank() && artistKey.isNotBlank()) {
            val platformCount = consensusSources["${detail.baseTitle}#$artistKey#${detail.versionKind.name}"]?.size ?: 1
            if (platformCount > 1) {
                score += minOf(24.0, (platformCount - 1) * 8.0)
            }
        }

        // 8. Gentle provider-rank preference & metadata completeness tiebreaker
        score += maxOf(0.0, 6.0 - sourceRank * 0.25)
        if (!track.artworkUrl.isNullOrBlank()) score += 0.5
        if ((track.durationMs ?: 0L) > 0L) score += 0.5

        ScoredTrack(track = track, score = score, sourceRank = sourceRank, originalIndex = idx)
    }.sortedWith(
        compareByDescending<ScoredTrack> { it.score }
            .thenBy { it.sourceRank }
            .thenBy { it.originalIndex },
    ).map { it.track }
}
