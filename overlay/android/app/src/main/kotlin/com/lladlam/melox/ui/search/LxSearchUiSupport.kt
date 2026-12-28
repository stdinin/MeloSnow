package com.lladlam.melox.ui.search

import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.SourceId
import com.lladlam.melox.core.music.provider.UnifiedMusicService
import com.lladlam.melox.core.music.provider.lxPlatformCodeOf
import com.lladlam.melox.core.network.LxMiguCatalog

internal const val LX_LIVE_SEARCH_DEBOUNCE_MS = 350L
internal const val LX_SUBMIT_SEARCH_DEBOUNCE_MS = 350L

/** Resolved live-preview search query and exact public catalog sources (never JS playback scripts). */
internal data class LxLiveSearchTarget(
    val query: String,
    val sources: Set<SourceId>,
)

/**
 * Adaptive debounce for live search ("输入即搜索"):
 * - Blank query: 0ms
 * - Single character: 360ms (suppresses noisy single-letter bursts)
 * - Short 2..3 Latin characters: 280ms
 * - >= 2 CJK characters or >= 4 Latin characters: 210ms (snappy LX-style response)
 */
internal fun lxAdaptiveLiveSearchDebounceMs(query: String): Long {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return 0L
    if (trimmed.length == 1) return 360L
    val hasCjk = trimmed.any { ch -> ch.code in 0x4E00..0x9FFF || ch.code in 0x3400..0x4DBF }
    return when {
        hasCjk && trimmed.length >= 2 -> 210L
        trimmed.length >= 4 -> 210L
        else -> 280L
    }
}

/** Adaptive debounce for LX tipSearch suggestions (faster once the user enters >= 2 chars). */
internal fun lxTipSearchDebounceMs(query: String): Long {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return 0L
    if (trimmed.length == 1) return 200L
    return 130L
}

/**
 * Computes ordered LX tipSearch platforms with multi-source fallback when allowed.
 * Primary platform is always tried first, followed by other whitelisted LX platforms.
 */
internal fun lxSuggestionPlatformOrder(
    primary: String,
    unifiedEnabled: Boolean,
    unifiedSources: Set<SourceId>,
    allowFallback: Boolean,
): List<String> {
    val cleanPrimary = primary.trim()
    if (cleanPrimary.isEmpty()) return emptyList()
    if (!allowFallback) return listOf(cleanPrimary)
    val preferredFallbackOrder = listOf("kw", "wy", "tx", "kg")
    val pool = if (unifiedEnabled) {
        val codes = unifiedSources.mapNotNull(::lxPlatformCodeOf).toSet()
        (preferredFallbackOrder + "mg").filter { it in codes }
    } else {
        preferredFallbackOrder
    }
    return buildList {
        add(cleanPrimary)
        pool.forEach { code -> if (code !in this) add(code) }
    }
}

/**
 * Whether catalog categories (Playlists / Albums / Artists) should execute via
 * multi-source [com.lladlam.melox.core.music.provider.LxUnifiedSearchEngine].
 */
internal fun usesUnifiedCatalogSearch(
    selectedPlugin: String?,
    unifiedEnabled: Boolean,
    unifiedSources: Set<SourceId>,
    currentSource: MusicSource,
): Boolean {
    if (selectedPlugin != null || !unifiedEnabled || unifiedSources.isEmpty()) return false
    return unifiedSources.size > 1 || unifiedSources.singleOrNull() != SourceId.fromBuiltIn(currentSource)
}

/**
 * Target public catalog sources for live search ("输入即搜索") while typing.
 * Never depends on JS playback scripts.
 */
internal fun lxLiveSearchSources(
    currentSource: MusicSource,
    unifiedEnabled: Boolean,
    unifiedSources: Set<SourceId>,
): Set<SourceId> =
    if (unifiedEnabled && unifiedSources.isNotEmpty()) unifiedSources
    else setOf(SourceId.fromBuiltIn(currentSource))

/**
 * Resolves exact live-preview query & source scope, supporting explicit Migu prefix (`mg:` / `咪咕：`),
 * Migu-only unified mode, multi-platform mixed mode, and single-source mode.
 */
internal fun lxLiveSearchTarget(
    rawQuery: String,
    currentSource: MusicSource,
    unifiedEnabled: Boolean,
    unifiedSources: Set<SourceId>,
): LxLiveSearchTarget? {
    val trimmed = rawQuery.trim()
    if (trimmed.isEmpty()) return null
    val miguPrefixed = LxMiguCatalog.keyword(trimmed)
    if (miguPrefixed != null) {
        return miguPrefixed.takeIf(String::isNotBlank)?.let {
            LxLiveSearchTarget(query = it, sources = setOf(SourceId.MiguPublicSearch))
        }
    }
    val sources = lxLiveSearchSources(currentSource, unifiedEnabled, unifiedSources)
    if (sources.isEmpty()) return null
    return LxLiveSearchTarget(query = trimmed, sources = sources)
}

/**
 * Formats non-blocking progressive status rows for slower platforms still arriving while
 * fast platforms are already rendered, reusing the existing failure banner slot.
 */
internal fun lxProgressiveSearchStatus(
    failures: List<UnifiedMusicService.SearchFailure>,
    pendingSources: Set<SourceId>,
): List<UnifiedMusicService.SearchFailure> {
    if (pendingSources.isEmpty()) return failures
    val pendingRows = pendingSources.sortedBy { it.value }.map { source ->
        UnifiedMusicService.SearchFailure(source, "加载中…")
    }
    return failures + pendingRows
}

/** Migu exposes public song lookup but not keyword-searchable catalog categories. */
internal fun lxUnifiedCatalogSearchSources(sources: Set<SourceId>): Set<SourceId> =
    sources - SourceId.MiguPublicSearch

internal fun lxMiguOnlyUnifiedSearch(
    selectedPlugin: String?,
    unifiedEnabled: Boolean,
    unifiedSources: Set<SourceId>,
): Boolean = selectedPlugin == null && unifiedEnabled && unifiedSources == setOf(SourceId.MiguPublicSearch)
