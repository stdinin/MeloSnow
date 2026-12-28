package com.lladlam.melox.ui.search

import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.SourceId
import com.lladlam.melox.core.music.provider.lxPlatformCodeOf

internal const val LX_LIVE_SEARCH_DEBOUNCE_MS = 350L
internal const val LX_SUBMIT_SEARCH_DEBOUNCE_MS = 350L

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

/** Migu exposes public song lookup but not keyword-searchable catalog categories. */
internal fun lxUnifiedCatalogSearchSources(sources: Set<SourceId>): Set<SourceId> =
    sources - SourceId.MiguPublicSearch

internal fun lxMiguOnlyUnifiedSearch(
    selectedPlugin: String?,
    unifiedEnabled: Boolean,
    unifiedSources: Set<SourceId>,
): Boolean = selectedPlugin == null && unifiedEnabled && unifiedSources == setOf(SourceId.MiguPublicSearch)
