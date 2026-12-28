package com.lladlam.melox.playback

import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.ProviderTrackMetadata
import com.lladlam.melox.core.provider.lxuser.LxUserScriptMetadata
import com.lladlam.melox.core.provider.lxuser.LxUserSourceRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CancellationException

class LxPlaybackPriorityTest {

    @Test
    fun jiexiangScriptIsPrioritizedAheadOfOtherEnabledJsSources() {
        val otherA = LxUserSourceRecord(
            id = "user_api_other_a",
            metadata = LxUserScriptMetadata(name = "洛雪备用源 A", version = "1.0.0"),
            enabled = true,
        )
        val disabledJiexiang = LxUserSourceRecord(
            id = "user_api_jiexiang_old",
            metadata = LxUserScriptMetadata(name = "杰翔音乐源旧版", version = "2.4.0"),
            enabled = false,
        )
        val jiexiang = LxUserSourceRecord(
            id = "user_api_jiexiang_249",
            metadata = LxUserScriptMetadata(
                name = "杰翔聚合音源",
                version = "2.4.9",
                homepage = "https://github.com/baiji6/molanyinyueyuan",
            ),
            enabled = true,
        )
        val otherB = LxUserSourceRecord(
            id = "user_api_other_b",
            metadata = LxUserScriptMetadata(name = "其他自定义音源 B", version = "1.2.0"),
            enabled = true,
        )

        assertTrue(isJiexiangSource(jiexiang))
        assertFalse(isJiexiangSource(otherA))

        val ordered = orderLxScriptsForPlayback(listOf(otherA, disabledJiexiang, jiexiang, otherB))
        assertEquals(
            listOf("user_api_jiexiang_249", "user_api_other_a", "user_api_other_b"),
            ordered.map { it.id },
        )
    }

    @Test
    fun fourTierPlaybackPriorityFallsBackCleanlyAfterJiexiangFailure() {
        val trace = mutableListOf<LxPlaybackTier>()

        // Case 1: Jiexiang succeeds -> stops at Tier 1
        val tier1 = LxPlaybackPriorityChain.resolve(
            resolveJiexiang = { trace += LxPlaybackTier.JiexiangJsSource; "https://cdn.jiexiang/1.flac" },
            resolveOtherJs = { trace += LxPlaybackTier.OtherJsSources; "https://cdn.other/1.mp3" },
            resolveNative = { trace += LxPlaybackTier.LxCompatibleNative; "https://cdn.native/1.mp3" },
            resolveLegacyFallback = { trace += LxPlaybackTier.LegacyFallback; "https://cdn.legacy/1.mp3" },
        )
        assertNotNull(tier1)
        assertEquals(LxPlaybackTier.JiexiangJsSource, tier1!!.tier)
        assertEquals("https://cdn.jiexiang/1.flac", tier1.value)
        assertEquals(listOf(LxPlaybackTier.JiexiangJsSource), trace)

        // Case 2: Jiexiang throws -> falls back to Tier 2 (other JS source)
        trace.clear()
        val tier2 = LxPlaybackPriorityChain.resolve(
            resolveJiexiang = { trace += LxPlaybackTier.JiexiangJsSource; throw IOException("jiexiang 502") },
            resolveOtherJs = { trace += LxPlaybackTier.OtherJsSources; "https://cdn.other/2.mp3" },
            resolveNative = { trace += LxPlaybackTier.LxCompatibleNative; "https://cdn.native/2.mp3" },
            resolveLegacyFallback = { trace += LxPlaybackTier.LegacyFallback; "https://cdn.legacy/2.mp3" },
        )
        assertEquals(LxPlaybackTier.OtherJsSources, tier2!!.tier)
        assertEquals(listOf(LxPlaybackTier.JiexiangJsSource, LxPlaybackTier.OtherJsSources), trace)
        assertFalse(tier2.attempts[0].succeeded)
        assertTrue(tier2.attempts[1].succeeded)

        // Case 3: Both JS tiers fail -> falls back to Tier 3 (LX-compatible native platform)
        trace.clear()
        val tier3 = LxPlaybackPriorityChain.resolve(
            resolveJiexiang = { trace += LxPlaybackTier.JiexiangJsSource; throw IOException("jiexiang timeout") },
            resolveOtherJs = { trace += LxPlaybackTier.OtherJsSources; null },
            resolveNative = { trace += LxPlaybackTier.LxCompatibleNative; "https://cdn.native/3.mp3" },
            resolveLegacyFallback = { trace += LxPlaybackTier.LegacyFallback; "https://cdn.legacy/3.mp3" },
        )
        assertEquals(LxPlaybackTier.LxCompatibleNative, tier3!!.tier)
        assertEquals(
            listOf(LxPlaybackTier.JiexiangJsSource, LxPlaybackTier.OtherJsSources, LxPlaybackTier.LxCompatibleNative),
            trace,
        )

        // Case 4: Tiers 1-3 fail -> falls back to Tier 4 (existing fallback mechanism)
        trace.clear()
        val tier4 = LxPlaybackPriorityChain.resolve(
            resolveJiexiang = { trace += LxPlaybackTier.JiexiangJsSource; throw IOException("jiexiang failed") },
            resolveOtherJs = { trace += LxPlaybackTier.OtherJsSources; throw IOException("other js failed") },
            resolveNative = { trace += LxPlaybackTier.LxCompatibleNative; throw IOException("vip required") },
            resolveLegacyFallback = { trace += LxPlaybackTier.LegacyFallback; "https://cdn.legacy/4.mp3" },
        )
        assertEquals(LxPlaybackTier.LegacyFallback, tier4!!.tier)
        assertEquals("https://cdn.legacy/4.mp3", tier4.value)
        assertEquals(LxPlaybackTier.entries, trace)

        // Case 5: All tiers fail -> returns null
        val none = LxPlaybackPriorityChain.resolve<String>(
            resolveJiexiang = { null },
            resolveOtherJs = { null },
            resolveNative = { null },
            resolveLegacyFallback = { null },
        )
        assertNull(none)
    }

    @Test
    fun cancellationStopsPlaybackChainImmediately() {
        var reachedTier2 = false
        assertThrows(CancellationException::class.java) {
            LxPlaybackPriorityChain.resolve(
                resolveJiexiang = { throw CancellationException("user skipped song") },
                resolveOtherJs = { reachedTier2 = true; "never" },
                resolveNative = { "never" },
                resolveLegacyFallback = { "never" },
            )
        }
        assertFalse(reachedTier2)
    }

    @Test
    fun rejectsCrossPlatformSongIdReuseAndCorruptedMetadata() {
        val wyTrack = MusicTrack(
            id = MusicResourceId(MusicSource.Netease, "186016"),
            title = "晴天",
            artists = listOf(MusicArtistRef(name = "周杰伦")),
            providerMetadata = ProviderTrackMetadata.Netease(numericId = 186016L),
        )
        val txTrack = MusicTrack(
            id = MusicResourceId(MusicSource.QQMusic, "0039MnYb0qxYhV"),
            title = "晴天",
            artists = listOf(MusicArtistRef(name = "周杰伦")),
            providerMetadata = ProviderTrackMetadata.QQMusic(songMid = "0039MnYb0qxYhV"),
        )
        val kwTrack = MusicTrack(
            id = MusicResourceId(MusicSource.Kuwo, "MUSIC_324244"),
            title = "晴天",
            artists = listOf(MusicArtistRef(name = "周杰伦")),
            providerMetadata = ProviderTrackMetadata.Kuwo(mid = 324244L),
        )

        // Valid same-platform mappings
        val validWy = validateLxTrackIdMapping(wyTrack, "wy")
        assertTrue(validWy is LxTrackIdValidation.Valid)
        assertEquals("186016", (validWy as LxTrackIdValidation.Valid).normalizedId)

        val validTx = validateLxTrackIdMapping(txTrack, "tx")
        assertTrue(validTx is LxTrackIdValidation.Valid)
        assertEquals("0039MnYb0qxYhV", (validTx as LxTrackIdValidation.Valid).normalizedId)

        val validKw = validateLxTrackIdMapping(kwTrack, "kw")
        assertTrue(validKw is LxTrackIdValidation.Valid)
        assertEquals("324244", (validKw as LxTrackIdValidation.Valid).normalizedId)

        // Forbidden: reusing NetEase ID as QQ/Kuwo/Kugou, or QQ ID as NetEase
        assertTrue(validateLxTrackIdMapping(wyTrack, "tx") is LxTrackIdValidation.Invalid)
        assertTrue(validateLxTrackIdMapping(wyTrack, "kw") is LxTrackIdValidation.Invalid)
        assertTrue(validateLxTrackIdMapping(txTrack, "wy") is LxTrackIdValidation.Invalid)

        // Forbidden: non-numeric NetEase ID (e.g. mistakenly stuffed QQ songmid into NetEase resource)
        val poisonedWy = MusicTrack(
            id = MusicResourceId(MusicSource.Netease, "0039MnYb0qxYhV"),
            title = "晴天",
            artists = listOf(MusicArtistRef(name = "周杰伦")),
        )
        assertTrue(validateLxTrackIdMapping(poisonedWy, "wy") is LxTrackIdValidation.Invalid)

        // Forbidden: mismatched numeric metadata vs track resource ID
        val mismatchedMeta = wyTrack.copy(providerMetadata = ProviderTrackMetadata.Netease(numericId = 999999L))
        assertTrue(validateLxTrackIdMapping(mismatchedMeta, "wy") is LxTrackIdValidation.Invalid)

        // Forbidden: foreign platform metadata attached to a track
        val foreignMeta = txTrack.copy(providerMetadata = ProviderTrackMetadata.Netease(numericId = 186016L))
        assertTrue(validateLxTrackIdMapping(foreignMeta, "tx") is LxTrackIdValidation.Invalid)

        // Forbidden: blank ID is rejected at MusicResourceId construction
        assertThrows(IllegalArgumentException::class.java) {
            MusicResourceId(MusicSource.QQMusic, "   ")
        }

        // Forbidden: non-numeric Kuwo rid and empty QQ songMid metadata
        val invalidKuwo = MusicTrack(
            id = MusicResourceId(MusicSource.Kuwo, "not_a_rid"),
            title = "晴天",
            artists = listOf(MusicArtistRef(name = "周杰伦")),
        )
        assertTrue(validateLxTrackIdMapping(invalidKuwo, "kw") is LxTrackIdValidation.Invalid)

        val emptyQqMid = txTrack.copy(providerMetadata = ProviderTrackMetadata.QQMusic(songMid = "   "))
        assertTrue(validateLxTrackIdMapping(emptyQqMid, "tx") is LxTrackIdValidation.Invalid)
    }
}
