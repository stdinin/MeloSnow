package com.lladlam.melox.playback

import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.SourceId
import com.lladlam.melox.core.music.provider.LxJsSourceCapability
import com.lladlam.melox.core.music.provider.LxJsSourceInterface
import com.lladlam.melox.core.music.provider.LxUnifiedSearchEngine
import com.lladlam.melox.core.music.provider.MusicProviderRegistry
import com.lladlam.melox.core.provider.lxuser.LxDeclaredCapabilities
import com.lladlam.melox.core.provider.lxuser.LxUserScriptMetadata
import com.lladlam.melox.core.provider.lxuser.LxUserSourceStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract tests replicating the declared metadata & action surface of
 * Jiexiang JS source (`@name 杰翔聚合音源`, `actions: ['musicUrl']` on tx/wy/kw/kg/mg,
 * no search/lyric/pic/album/artist).
 */
class LxJiexiangContractTest {

    private val syntheticJiexiangScript = """
        /*!
         * @name 杰翔聚合音源
         * @description Synthetic contract test fixture matching Jiexiang actions surface
         * @version 2.4.9
         * @homepage https://github.com/baiji6/molanyinyueyuan
         */
        const { EVENT_NAMES, on, send } = globalThis.lx;
        on(EVENT_NAMES.request, ({ source, action, info }) => {
          switch (action) {
            case 'musicUrl':
              return Promise.resolve('https://cdn.example/' + source + '/' + (info.musicInfo.songmid || 'unknown') + '.flac');
            default:
              return Promise.reject('action not support: ' + action);
          }
        });
    """.trimIndent()

    @Test
    fun recognizesJiexiangMetadataAndEnforcesPlaybackOnlyCapabilities() {
        assertTrue(LxUserSourceStore.looksLikeLxMusicSource(syntheticJiexiangScript))
        val metadata = LxUserScriptMetadata.parse(syntheticJiexiangScript)
        assertEquals("杰翔聚合音源", metadata.name)
        assertEquals("2.4.9", metadata.version)
        assertEquals("https://github.com/baiji6/molanyinyueyuan", metadata.homepage)
        assertTrue(isJiexiangMetadata(metadata))

        // Mirror Jiexiang's exact EVENT_NAMES.inited capability declaration
        val declared = LxDeclaredCapabilities().apply {
            beginDeclaration()
            addMusicSource("tx", listOf("128k", "320k", "flac"), listOf("musicUrl"))
            addMusicSource("wy", listOf("128k", "320k", "flac"), listOf("musicUrl"))
            addMusicSource("kw", listOf("128k", "320k"), listOf("musicUrl"))
            addMusicSource("kg", listOf("128k", "320k"), listOf("musicUrl"))
            addMusicSource("mg", listOf("128k", "320k", "flac"), listOf("musicUrl"))
        }
        val platforms = listOf("tx", "wy", "kw", "kg", "mg")
        for (platform in platforms) {
            assertTrue("should support $platform", declared.supportsSource(platform))
            assertTrue("should support musicUrl on $platform", declared.supportsAction(platform, "musicUrl"))
            assertFalse("must not claim search on $platform", declared.supportsAction(platform, "search"))
            assertFalse("must not claim lyric on $platform", declared.supportsAction(platform, "lyric"))
            assertFalse("must not claim pic on $platform", declared.supportsAction(platform, "pic"))
            assertFalse("must not claim album on $platform", declared.supportsAction(platform, "album"))
            assertFalse("must not claim artist on $platform", declared.supportsAction(platform, "artist"))
        }

        val capability = LxJsSourceCapability(
            scriptId = "user_api_jiexiang_249",
            displayName = metadata.name.orEmpty(),
            enabled = true,
            declaredPlatforms = platforms.associateWith { setOf("musicUrl") },
        )
        assertFalse(capability.supports(LxJsSourceInterface.Search))
        assertTrue(capability.supports(LxJsSourceInterface.MusicUrl))
        assertFalse(capability.canParticipateInSearch)
        assertTrue(capability.canParticipateInPlayback)

        // Public catalog search plan stays completely decoupled from playback-only Jiexiang script
        val engine = LxUnifiedSearchEngine(MusicProviderRegistry(emptyList()))
        val requested = setOf(
            SourceId.fromBuiltIn(MusicSource.Netease),
            SourceId.fromBuiltIn(MusicSource.QQMusic),
            SourceId.fromBuiltIn(MusicSource.Kuwo),
            SourceId.fromBuiltIn(MusicSource.Kugou),
        )
        val plan = engine.planSources(requested, listOf(capability))
        assertEquals(requested.size, plan.catalogSources.size)
        assertEquals(1, plan.excludedJsSources.size)
        assertEquals("杰翔聚合音源", plan.excludedJsSources.single().displayName)
    }
}
