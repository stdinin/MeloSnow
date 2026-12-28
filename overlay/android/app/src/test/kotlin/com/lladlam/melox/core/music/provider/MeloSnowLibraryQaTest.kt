package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.music.model.*
import com.lladlam.melox.core.provider.lxuser.LxUserScriptMetadata
import com.lladlam.melox.core.provider.lxuser.LxUserSourceStore
import com.lladlam.melox.core.provider.lxuser.buildLxMusicInfo
import org.junit.Assert.*
import org.junit.Test

/** QA regression coverage for multi-platform library transfer, cross-platform matching, and LX source contracts. */
class MeloSnowLibraryQaTest {
    private val neteaseTrack = MusicTrack(
        id = MusicResourceId(MusicSource.Netease, "186016"),
        title = "晴天",
        artists = listOf(MusicArtistRef(MusicResourceId(MusicSource.Netease, "6452"), "周杰伦")),
        album = MusicAlbumRef(MusicResourceId(MusicSource.Netease, "18905"), "叶惠美"),
        durationMs = 269_000L,
        isrc = "TWD950312103",
        bestQuality = AudioQualityTier.High,
        providerMetadata = ProviderTrackMetadata.Netease(186016L),
    )

    private val qqTrack = MusicTrack(
        id = MusicResourceId(MusicSource.QQMusic, "0039MnYb0qxYhV"),
        title = "晴天",
        artists = listOf(MusicArtistRef(MusicResourceId(MusicSource.QQMusic, "0025NhlN2yWrP4"), "周杰伦")),
        album = MusicAlbumRef(MusicResourceId(MusicSource.QQMusic, "000MkMni19ClKG"), "叶惠美"),
        durationMs = 269_500L,
        isrc = "TWD950312103",
        bestQuality = AudioQualityTier.Lossless,
        providerMetadata = ProviderTrackMetadata.QQMusic("0039MnYb0qxYhV", "0039MnYb0qxYhV", 97773L),
    )

    private val kuwoTrack = MusicTrack(
        id = MusicResourceId(MusicSource.Kuwo, "228908"),
        title = "晴天 (Live)",
        artists = listOf(MusicArtistRef(name = "周杰伦")),
        durationMs = 285_000L,
        isrc = "TWD950499999",
        providerMetadata = ProviderTrackMetadata.Kuwo(228908L),
    )

    private val kugouTrack = MusicTrack(
        id = MusicResourceId(MusicSource.Kugou, "AABBCCDDEEFF00112233445566778899"),
        title = "七里香",
        artists = listOf(MusicArtistRef(name = "周杰伦")),
        durationMs = 299_000L,
        providerMetadata = ProviderTrackMetadata.Kugou(
            hash = "AABBCCDDEEFF00112233445566778899",
            albumAudioId = 100200L,
            albumId = "500600",
            audioId = 9001L,
            qualityVariants = mapOf(
                "128k" to ProviderTrackMetadata.KugouVariant("HASH128", 4_200_000L),
                "320k" to ProviderTrackMetadata.KugouVariant("HASH320", 10_500_000L),
            ),
        ),
    )

    private val miguTrack = MusicTrack(
        id = MusicResourceId(requireNotNull(SourceId.parse("migu")), "1001.60054701923"),
        title = "稻香",
        artists = listOf(MusicArtistRef(name = "周杰伦")),
        durationMs = 223_000L,
        bestQuality = AudioQualityTier.Lossless,
        providerMetadata = ProviderTrackMetadata.Migu(
            audioFormats = mapOf(AudioQualityTier.High to 8_900_000L, AudioQualityTier.Lossless to 26_000_000L),
            lrcUrl = "https://example.invalid/private.lrc?token=secret",
        ),
    )

    @Test
    fun multiPlatformLibraryTransferPreservesAllFiveCatalogsWithoutLeakingSecrets() {
        val wyRow = MusicPlaylistSummary(MusicResourceId(MusicSource.Netease, "pl-wy"), "网易自建", artworkUrl = "https://example.invalid/c.jpg?cookie=leak")
        val qqRow = MusicPlaylistSummary(MusicResourceId(MusicSource.QQMusic, "pl-qq"), "QQ自建")
        val wyKey = ImportedPlaylists.key("acct-wy", wyRow.id)
        val qqKey = ImportedPlaylists.key("acct-qq", qqRow.id)
        val albumKey = ImportedCollections.key(SourceId.fromBuiltIn(MusicSource.Netease), "acct-wy", "albums")
        val artistKey = ImportedCollections.key(SourceId.fromBuiltIn(MusicSource.QQMusic), "acct-qq", "artists")

        val snapshot = LibrarySnapshot(
            favorites = listOf(neteaseTrack, qqTrack, kuwoTrack, kugouTrack, miguTrack),
            playlists = listOf(
                TransferPlaylist(wyKey, wyRow, listOf(neteaseTrack, neteaseTrack)),
                TransferPlaylist(qqKey, qqRow, listOf(qqTrack)),
            ),
            collections = listOf(
                TransferCollection(albumKey, listOf(SavedCard(MusicResourceId(MusicSource.Netease, "18905"), "叶惠美", "https://example.invalid/a?token=leak", "周杰伦"))),
                TransferCollection(artistKey, listOf(SavedCard(MusicResourceId(MusicSource.QQMusic, "0025NhlN2yWrP4"), "周杰伦", null, "华语"))),
            ),
        )

        val encoded = LibraryTransfer.encodeSnapshot(snapshot)
        val rawText = encoded.decodeToString()
        assertFalse(rawText.contains("secret"))
        assertFalse(rawText.contains("leak"))
        assertFalse(rawText.contains("acct-wy"))
        assertFalse(rawText.contains("acct-qq"))

        val decoded = LibraryTransfer.decodeSnapshot(encoded.inputStream())
        assertEquals(5, decoded.favorites.size)
        assertEquals(2, decoded.playlists.size)
        assertEquals(2, decoded.playlists.first { it.key == wyKey }.tracks.size)
        assertEquals(2, decoded.collections.size)
        assertNull(decoded.collections.first { it.key == albumKey }.rows.single().image)
    }

    @Test
    fun unifiedFavoritesMergePreservesDistinctIsrcRecordingsAndKeepsExistingChoice() {
        // Distinct ISRC recordings (studio vs live) are both preserved rather than collapsed.
        val merged = mergeImportedFavorites(
            before = listOf(neteaseTrack),
            current = listOf(neteaseTrack),
            imported = listOf(qqTrack, kuwoTrack),
        )
        assertTrue(merged.any { it.id == neteaseTrack.id })
        assertTrue(merged.any { it.id == kuwoTrack.id })
        // Same song with identical ISRC does not duplicate.
        assertEquals(2, merged.size)
    }

    @Test
    fun lxUserSourceRecognitionMetadataAndFlatMusicInfoCoverAllFivePlatforms() {
        val syntheticMultiSourceScript = """
            /*!
             * @name 聚合测试音源
             * @description 支持五平台曲目解析
             * @version 2.4.9
             * @author QA Fixture
             * @homepage https://example.invalid/source
             * @changelog
                1. 测试多行变更日志
                2. 验证头部解析
             */
            const { EVENT_NAMES, request, on, send, utils, currentScriptInfo } = globalThis.lx
            on(EVENT_NAMES.request, ({ action, source, info }) => Promise.resolve(''))
            send(EVENT_NAMES.inited, { status: true, sources: {} })
        """.trimIndent()

        assertTrue(LxUserSourceStore.looksLikeLxMusicSource(syntheticMultiSourceScript))
        val meta = LxUserScriptMetadata.parse(syntheticMultiSourceScript)
        assertEquals("聚合测试音源", meta.name)
        assertEquals("2.4.9", meta.version)
        assertEquals("QA Fixture", meta.author)

        val txInfo = buildLxMusicInfo(qqTrack, "tx", "flac")
        assertEquals("0039MnYb0qxYhV", txInfo["songmid"])
        assertEquals("0039MnYb0qxYhV", txInfo["strMediaMid"])

        val wyInfo = buildLxMusicInfo(neteaseTrack, "wy", "320k")
        assertEquals("186016", wyInfo["songmid"])
        assertEquals("186016", wyInfo["id"])

        val kwInfo = buildLxMusicInfo(kuwoTrack, "kw", "320k")
        assertEquals("228908", kwInfo["songmid"])

        val kgInfo = buildLxMusicInfo(kugouTrack, "kg", "320k")
        assertEquals("AABBCCDDEEFF00112233445566778899", kgInfo["hash"])
        @Suppress("UNCHECKED_CAST")
        val kgTypes = kgInfo["_types"] as Map<String, Map<String, Any?>>
        assertEquals("HASH320", kgTypes["320k"]?.get("hash"))

        val mgInfo = buildLxMusicInfo(miguTrack, "mg", "flac")
        assertEquals("60054701923", mgInfo["copyrightId"])
        assertEquals("1001", mgInfo["songmid"])
    }
}
