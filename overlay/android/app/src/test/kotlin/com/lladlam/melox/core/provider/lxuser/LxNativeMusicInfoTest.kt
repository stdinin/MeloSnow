package com.lladlam.melox.core.provider.lxuser

import com.lladlam.melox.core.music.model.*
import com.lladlam.melox.core.network.LxMiguCatalog
import com.lladlam.melox.playback.LxTrackIdValidation
import com.lladlam.melox.playback.validateLxTrackIdMapping
import org.junit.Assert.*
import org.junit.Test

class LxNativeMusicInfoTest {
    @Test fun nativeIdsAndCollaboratorNamesReachScriptWithoutChangingUi() {
        val track = MusicTrack(
            MusicResourceId(SourceId.fromBuiltIn(MusicSource.QQMusic), "wrapped-id"),
            "Demo", listOf(MusicArtistRef(name = "A/B"), MusicArtistRef(name = "C")),
            providerMetadata = ProviderTrackMetadata.QQMusic("original-mid", "media-mid", 42),
        )
        val info = buildLxMusicInfo(track, "tx", "128k")
        assertEquals("original-mid", info["songmid"])
        assertEquals("media-mid", info["strMediaMid"])
        assertEquals(42L, info["songId"])
        assertEquals("A/B、C", info["singer"])
        assertEquals("A/B / C", track.artistText)
        assertEquals("123", buildLxMusicInfo(track.copy(
            providerMetadata = ProviderTrackMetadata.Kuwo(123)), "kw", "128k")["songmid"])
    }

    @Test fun miguMetadataUsesCatalogTypesAndLyricAddressesOnly() {
        val track = MusicTrack(
            MusicResourceId(LxMiguCatalog.source, "songId.copyrightId"),
            "Demo", emptyList(),
            providerMetadata = ProviderTrackMetadata.Migu(
                mapOf(AudioQualityTier.Standard to 1024L, AudioQualityTier.HiResolution to null),
                lrcUrl = "https://example.test/demo.lrc",
            ),
        )
        val info = buildLxMusicInfo(track, "mg", "flac24bit")
        assertEquals("songId", info["songmid"])
        assertEquals("copyrightId", info["copyrightId"])
        assertEquals("https://example.test/demo.lrc", info["lrcUrl"])
        assertNull(info["mrcUrl"])
        assertEquals(mapOf(
            "128k" to mapOf("size" to "1.00 KiB"),
            "flac24bit" to mapOf("size" to null),
        ), info["_types"])
        assertEquals(info["lrcUrl"], (info["meta"] as Map<*, *>)["lrcUrl"])
    }

    @Test fun fiveNativeContractsUseOnlyTheirOwnIdsAndQualityMetadata() {
        data class Fixture(val code: String, val track: MusicTrack, val songmid: String)
        fun track(source: MusicSource, id: String, meta: ProviderTrackMetadata) =
            MusicTrack(MusicResourceId(source, id), "Fixture", listOf(MusicArtistRef(name = "A")),
                durationMs = 63000L, providerMetadata = meta)
        val fixtures = listOf(
            Fixture("wy", track(MusicSource.Netease, "42", ProviderTrackMetadata.Netease(42)), "42"),
            Fixture("tx", track(MusicSource.QQMusic, "mid", ProviderTrackMetadata.QQMusic("mid", "media", 77)), "mid"),
            Fixture("kw", track(MusicSource.Kuwo, "MUSIC_123", ProviderTrackMetadata.Kuwo(123)), "123"),
            Fixture("kg", track(MusicSource.Kugou, "basehash", ProviderTrackMetadata.Kugou(
                hash = "basehash", albumAudioId = 13, albumId = "14", audioId = 15,
                qualityVariants = mapOf("128k" to ProviderTrackMetadata.KugouVariant("basehash", 1024),
                    "flac" to ProviderTrackMetadata.KugouVariant("flachash", 4096)),
            )), "15"),
            Fixture("mg", MusicTrack(MusicResourceId(LxMiguCatalog.source, "song.copyright"), "Fixture",
                listOf(MusicArtistRef(name = "A")), durationMs = 63000L,
                providerMetadata = ProviderTrackMetadata.Migu(mapOf(AudioQualityTier.Lossless to 4096))), "song"),
        )
        for (fixture in fixtures) {
            assertTrue(fixture.code, validateLxTrackIdMapping(fixture.track, fixture.code) is LxTrackIdValidation.Valid)
            val info = buildLxMusicInfo(fixture.track, fixture.code, "flac")
            assertEquals(fixture.code, info["source"])
            assertEquals(fixture.songmid, info["songmid"])
            assertEquals("01:03", info["interval"])
            assertEquals("flac", info["quality"])
            assertEquals("Fixture", info["name"])
            if (fixture.code == "kg") {
                assertEquals("basehash", info["hash"])
                assertEquals(13L, info["albumAudioId"])
                assertEquals("14", info["albumId"])
                assertEquals(mapOf("size" to "4.00 KiB", "hash" to "flachash"),
                    (info["_types"] as Map<*, *>)["flac"])
            }
        }
    }

    @Test fun miguRejectsForeignMetadataEvenWithWellFormedCompositeId() {
        val track = MusicTrack(MusicResourceId(LxMiguCatalog.source, "song.copyright"),
            "Fixture", emptyList(), providerMetadata = ProviderTrackMetadata.QQMusic("wrong"))
        assertTrue(validateLxTrackIdMapping(track, "mg") is LxTrackIdValidation.Invalid)
        assertTrue(validateLxTrackIdMapping(track.copy(providerMetadata = ProviderTrackMetadata.Empty), "mg") is LxTrackIdValidation.Valid)
    }
}
