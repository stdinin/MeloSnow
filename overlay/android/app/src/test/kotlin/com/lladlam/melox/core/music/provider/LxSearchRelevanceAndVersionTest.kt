package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.music.model.MusicAlbumRef
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LxSearchRelevanceAndVersionTest {

    private fun track(
        source: MusicSource,
        id: String,
        title: String,
        artist: String,
        album: String? = "默认专辑",
        durationMs: Long? = 240_000L,
    ) = MusicTrack(
        id = MusicResourceId(source, id),
        title = title,
        artists = listOf(MusicArtistRef(name = artist)),
        album = album?.let { MusicAlbumRef(name = it) },
        durationMs = durationMs,
        artworkUrl = "https://img.example/$id.jpg",
    )

    @Test
    fun defaultSongQueryRanksStudioOriginalAboveDjLiveRemixAndInstrumental() {
        val candidates = listOf(
            track(MusicSource.Kuwo, "kw-dj", "晴天 (DJ版)", "周杰伦", "叶惠美"),
            track(MusicSource.Kugou, "kg-inst", "晴天 (伴奏)", "周杰伦", "叶惠美"),
            track(MusicSource.QQMusic, "tx-live", "晴天 (Live)", "周杰伦", "无与伦比演唱会"),
            track(MusicSource.Netease, "wy-orig", "晴天", "周杰伦", "叶惠美"),
            track(MusicSource.QQMusic, "tx-orig", "晴天", "周杰伦", "叶惠美"),
        )
        val ranked = lxDeduplicateAndRankSongs("晴天", candidates)
        assertEquals("晴天", ranked.first().title)
        assertEquals(LxSongVersion.Original, ranked.first().version)
        assertTrue(
            "Instrumental should rank below studio original",
            ranked.indexOfFirst { it.originalId == "wy-orig" } < ranked.indexOfFirst { it.originalId == "kg-inst" },
        )
    }

    @Test
    fun explicitVersionQueryBoostsRequestedVersionToTop() {
        val candidates = listOf(
            track(MusicSource.Netease, "wy-orig", "晴天", "周杰伦", "叶惠美"),
            track(MusicSource.QQMusic, "tx-live", "晴天 (Live)", "周杰伦", "无与伦比演唱会"),
            track(MusicSource.Kuwo, "kw-inst", "晴天 (伴奏)", "周杰伦", "叶惠美"),
            track(MusicSource.Kugou, "kg-dj", "晴天 (DJ版)", "周杰伦", "叶惠美"),
        )
        assertEquals("tx-live", lxDeduplicateAndRankSongs("晴天 live", candidates).first().originalId)
        assertEquals("kw-inst", lxDeduplicateAndRankSongs("晴天 伴奏", candidates).first().originalId)
        assertEquals("kg-dj", lxDeduplicateAndRankSongs("晴天 dj", candidates).first().originalId)
    }

    @Test
    fun albumAndCombinedArtistTitleQueriesRankExactMatchesFirst() {
        val candidates = listOf(
            track(MusicSource.Kuwo, "kw-noise", "随便一首歌", "某歌手", "无关专辑"),
            track(MusicSource.Netease, "wy-album", "以父之名", "周杰伦", "叶惠美"),
            track(MusicSource.QQMusic, "tx-album", "晴天", "周杰伦", "叶惠美"),
        )
        val albumRanked = lxDeduplicateAndRankSongs("叶惠美", candidates)
        assertEquals("叶惠美", albumRanked.first().album)
        assertEquals("kw-noise", albumRanked.last().originalId)

        val combinedCandidates = listOf(
            track(MusicSource.Kugou, "kg-cover", "晴天 (翻唱)", "翻唱达人", "翻唱合集"),
            track(MusicSource.Kuwo, "kw-other", "晴天", "别的歌手", "别的专辑"),
            track(MusicSource.Netease, "wy-jay", "晴天", "周杰伦", "叶惠美"),
        )
        val combinedRanked = lxDeduplicateAndRankSongs("周杰伦 晴天", combinedCandidates)
        assertEquals("wy-jay", combinedRanked.first().originalId)
    }

    @Test
    fun allNineDistinctVersionClassesAreProtectedFromFalseDeduplication() {
        val variants = listOf(
            track(MusicSource.Netease, "1", "晴天", "周杰伦", "叶惠美"),
            track(MusicSource.Netease, "2", "晴天 (Live)", "周杰伦", "叶惠美"),
            track(MusicSource.Netease, "3", "晴天 (DJ版)", "周杰伦", "叶惠美"),
            track(MusicSource.Netease, "4", "晴天 (Remix)", "周杰伦", "叶惠美"),
            track(MusicSource.Netease, "5", "晴天 (伴奏)", "周杰伦", "叶惠美"),
            track(MusicSource.Netease, "6", "晴天 (木吉他版)", "周杰伦", "叶惠美"),
            track(MusicSource.Netease, "7", "晴天 (翻唱)", "周杰伦", "叶惠美"),
            track(MusicSource.Netease, "8", "晴天 (Speed Up)", "周杰伦", "叶惠美"),
            track(MusicSource.Netease, "9", "晴天 (Demo)", "周杰伦", "叶惠美"),
        )
        val collapsed = lxDeduplicateAndRankSongs("晴天", variants, LxUnifiedDeduplicationMode.CollapseIdenticalRecording)
        assertEquals(9, collapsed.size)
        assertEquals(
            variants.map { it.id.value }.toSet(),
            collapsed.map { it.originalId }.toSet(),
        )
    }

    @Test
    fun multiPlatformConsensusAndRelevanceDemoteUnrelatedFallbackNoise() {
        val candidates = listOf(
            // Simulated Migu unrelated fallback item arriving at rank 0
            track(MusicSource.Kuwo, "mg-fallback", "本草纲目", "周杰伦", "依然范特西"),
            // Genuine English matches from multiple platforms
            track(MusicSource.Netease, "wy-en", "Shape of You", "Ed Sheeran", "Divide"),
            track(MusicSource.QQMusic, "tx-en", "Shape of You", "Ed Sheeran", "Divide"),
        )
        val ranked = lxDeduplicateAndRankSongs("Shape of You", candidates)
        assertEquals("Shape of You", ranked[0].title)
        assertEquals("Shape of You", ranked[1].title)
        assertEquals("mg-fallback", ranked.last().originalId)
    }
}
