package com.lladlam.melox.core.provider.lxuser

import com.lladlam.melox.core.music.model.*
import com.lladlam.melox.core.network.LxMiguCatalog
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
}
