package com.lladlam.melox.ui.search

import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.SourceId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LxSearchUiSupportTest {

    @Test
    fun suggestionPlatformOrderRespectsPrimaryAndFallbackPool() {
        val sources = setOf(
            SourceId.fromBuiltIn(MusicSource.Netease),
            SourceId.fromBuiltIn(MusicSource.QQMusic),
            SourceId.fromBuiltIn(MusicSource.Kuwo),
        )
        assertEquals(
            listOf("wy", "kw", "tx"),
            lxSuggestionPlatformOrder("wy", unifiedEnabled = true, unifiedSources = sources, allowFallback = true),
        )
        assertEquals(
            listOf("mg"),
            lxSuggestionPlatformOrder("mg", unifiedEnabled = true, unifiedSources = sources, allowFallback = false),
        )
        assertEquals(
            listOf("tx", "kw", "wy", "kg"),
            lxSuggestionPlatformOrder("tx", unifiedEnabled = false, unifiedSources = emptySet(), allowFallback = true),
        )
    }

    @Test
    fun unifiedCatalogSearchActivatesForMultiSourceAndDifferentSingleWhitelist() {
        val wy = SourceId.fromBuiltIn(MusicSource.Netease)
        val tx = SourceId.fromBuiltIn(MusicSource.QQMusic)
        assertTrue(usesUnifiedCatalogSearch(null, unifiedEnabled = true, unifiedSources = setOf(wy, tx), currentSource = MusicSource.Netease))
        assertTrue(usesUnifiedCatalogSearch(null, unifiedEnabled = true, unifiedSources = setOf(tx), currentSource = MusicSource.Netease))
        assertFalse(usesUnifiedCatalogSearch(null, unifiedEnabled = true, unifiedSources = setOf(wy), currentSource = MusicSource.Netease))
        assertFalse(usesUnifiedCatalogSearch("plugin:foo", unifiedEnabled = true, unifiedSources = setOf(wy, tx), currentSource = MusicSource.Netease))
        assertFalse(usesUnifiedCatalogSearch(null, unifiedEnabled = false, unifiedSources = setOf(wy, tx), currentSource = MusicSource.Netease))
    }

    @Test
    fun liveSearchSourcesUseWhitelistWhenUnifiedOrCurrentSourceOtherwise() {
        val wy = SourceId.fromBuiltIn(MusicSource.Netease)
        val tx = SourceId.fromBuiltIn(MusicSource.QQMusic)
        assertEquals(
            setOf(wy, tx),
            lxLiveSearchSources(MusicSource.Netease, unifiedEnabled = true, unifiedSources = setOf(wy, tx)),
        )
        assertEquals(
            setOf(tx),
            lxLiveSearchSources(MusicSource.QQMusic, unifiedEnabled = false, unifiedSources = setOf(wy)),
        )
    }
    @Test
    fun checkedMiguRoutesPlainKeywordsAndKeepsCatalogScopeSeparate() {
        val wy = SourceId.fromBuiltIn(MusicSource.Netease)
        val mg = SourceId.MiguPublicSearch
        assertEquals(setOf(wy, mg), lxLiveSearchSources(MusicSource.Netease, true, setOf(wy, mg)))
        assertEquals(setOf(mg), lxLiveSearchSources(MusicSource.Netease, true, setOf(mg)))
        assertEquals(setOf(wy), lxLiveSearchSources(MusicSource.Netease, false, setOf(mg)))
        assertEquals(setOf(wy), lxUnifiedCatalogSearchSources(setOf(wy, mg)))
        assertTrue(lxMiguOnlyUnifiedSearch(null, true, setOf(mg)))
        assertFalse(lxMiguOnlyUnifiedSearch(null, true, setOf(wy, mg)))
        assertFalse(lxMiguOnlyUnifiedSearch(null, false, setOf(mg)))
        assertEquals(SubmittedSongSearchRoute.ExactWhitelist,
            submittedSongSearchRoute(MusicSource.Netease, false, true, setOf(mg), false))
        assertEquals(SubmittedSongSearchRoute.ExactWhitelist,
            submittedSongSearchRoute(MusicSource.Netease, false, true, setOf(wy, mg), false))
        assertEquals(SubmittedSongSearchRoute.NeteaseRows,
            submittedSongSearchRoute(MusicSource.Netease, false, false, setOf(mg), false))
        assertEquals(listOf("wy", "mg"), lxSuggestionPlatformOrder("wy", true, setOf(wy, mg), true))
        assertEquals(listOf("mg"), lxSuggestionPlatformOrder("mg", true, setOf(mg), true))
        assertEquals(listOf("wy"), lxSuggestionPlatformOrder("wy", true, setOf(wy), true))
    }
}
