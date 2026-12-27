package com.lladlam.melox.core.network

import com.lladlam.melox.core.music.model.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LxMiguCatalogTest {
    @Test fun suggestionOnlyAddsOnePrefixToPlainQueries() {
        assertEquals("demo", LxMiguCatalog.keyword(requireNotNull(LxMiguCatalog.suggestion(" demo "))))
        assertNull(LxMiguCatalog.suggestion("MG:demo"))
        assertNull(LxMiguCatalog.suggestion("咪咕：demo"))
        assertNull(LxMiguCatalog.suggestion("https://example.org/song"))
        assertNull(LxMiguCatalog.suggestion("  "))
    }

    @Test fun groupedRowsPreserveBothIdentifiers() {
        val result = LxMiguCatalog.parse(JSONObject("""{"code":"000000","songResultData":{"totalCount":3,"resultList":[[
            {"songId":"23","copyrightId":"C1","name":"A","duration":93,"singerList":[{"name":"B"}]},
            {"songId":"24","copyrightId":"C1","name":"A"},{"songId":"25","name":"invalid"}]]}}"""), 1, 2)
        assertTrue(result.hasMore)
        val row = result.items.single()
        assertEquals(93000L, row.durationMs)
        assertEquals("B", row.artistText)
        val restored = requireNotNull(MeloXTrackJson.decode(MeloXTrackJson.encode(row)))
        val info = com.lladlam.melox.core.provider.lxuser.buildLxMusicInfo(restored, "mg", "320k")
        assertEquals("23", info["songmid"])
        assertEquals("C1", info["copyrightId"])
        assertEquals("23" to "C1", LxMiguCatalog.ids(row.id))
        assertNull(LxMiguCatalog.ids(MusicResourceId(MusicSource.Kuwo, row.id.value)))
        assertEquals("abc", LxMiguCatalog.keyword("咪咕： abc"))
        assertNull(LxMiguCatalog.keyword("abc"))
    }

    @Test fun coverFallbacksAndNullableFieldsDoNotTurnIntoLiteralNull() {
        val rows = LxMiguCatalog.parse(JSONObject("""{"code":"000000","songResultData":{"resultList":[[
            {"songId":23,"copyrightId":"C1","name":"A","album":null,"albumId":"11",
              "img3":null,"img2":"/p/relative.jpg","singerList":[{"name":null},{"name":"null"},{"name":"Artist"}]},
            {"songId":"24","copyrightId":"C2","name":"B","album":"Album","albumId":null,
              "img3":"http://example.org/cover.jpg"},
            {"songId":"25","copyrightId":"C3","name":"C","album":"null","img3":"data:image/png;base64,AA",
              "img2":"//example.org/other.jpg"},
            {"songId":"26","copyrightId":"C4","name":"D","album":"None","albumId":0,
              "img3":"null"},
            {"songId":"null","copyrightId":"C5","name":"invalid"},
            {"songId":"28","copyrightId":"C6","name":null}]]}}"""), 1, 20).items
        assertEquals(4, rows.size)
        assertEquals("Artist", rows[0].artistText)
        assertNull(rows[0].album)
        assertEquals("https://d.musicapp.migu.cn/p/relative.jpg", rows[0].artworkUrl)
        assertEquals("https://example.org/cover.jpg", rows[1].artworkUrl)
        assertEquals("Album", rows[1].album?.name)
        assertNull(rows[1].album?.id)
        assertEquals("https://example.org/other.jpg", rows[2].artworkUrl)
        assertNull(rows[2].album)
        assertNull(rows[3].artworkUrl)
        assertNull(rows[3].album?.id)
    }

    @Test fun advertisedFormatsAndLyricAddressesPersistAsMetadata() {
        val rows = LxMiguCatalog.parse(JSONObject("""{"code":"000000","songResultData":{"resultList":[[
            {"songId":"23","copyrightId":"C1","name":"A",
              "audioFormats":[{"formatType":"PQ","asize":123,"isize":321},
                {"formatType":"HQ","asize":null,"isize":"456"},
                {"formatType":"SQ"},{"formatType":"ZQ24","asize":800},
                {"formatType":"ZQ","asize":900},{"formatType":"UNKNOWN","asize":1000}],
              "lrcUrl":"https://example.org/a.lrc","mrcurl":"https://example.org/a.mrc","trcUrl":"/a.trc"},
            {"songId":"24","copyrightId":"C2","name":"B","audioFormats":[{"formatType":"HQ"}],
              "lrcUrl":null,"mrcUrl":"https://example.org/b.mrc","trcUrl":"null"},
            {"songId":"25","copyrightId":"C3","name":"C","audioFormats":[{"formatType":"ZQ","isize":444}]},
            {"songId":"26","copyrightId":"C4","name":"D"}]]}}"""), 1, 20).items
        val metadata = rows[0].providerMetadata as ProviderTrackMetadata.Migu
        assertEquals(mapOf(
            AudioQualityTier.Standard to 123L,
            AudioQualityTier.High to 456L,
            AudioQualityTier.Lossless to null,
            AudioQualityTier.HiResolution to 800L,
        ), metadata.audioFormats)
        assertEquals(AudioQualityTier.HiResolution, rows[0].bestQuality)
        assertNull(rows[0].bestBitrate)
        assertEquals("https://example.org/a.lrc", metadata.lrcUrl)
        assertEquals("https://example.org/a.mrc", metadata.mrcUrl)
        assertEquals("/a.trc", metadata.trcUrl)
        for (row in rows) {
            val restored = requireNotNull(MeloXTrackJson.decode(MeloXTrackJson.encode(row)))
            assertEquals(row.providerMetadata, restored.providerMetadata)
            assertEquals(row.bestQuality, restored.bestQuality)
            assertEquals(row.bestBitrate, restored.bestBitrate)
        }
        val high = rows[1].providerMetadata as ProviderTrackMetadata.Migu
        assertEquals(AudioQualityTier.High, rows[1].bestQuality)
        assertEquals(320_000, rows[1].bestBitrate)
        assertNull(high.lrcUrl)
        assertEquals("https://example.org/b.mrc", high.mrcUrl)
        assertNull(high.trcUrl)
        assertEquals(AudioQualityTier.HiResolution, rows[2].bestQuality)
        assertNull(rows[3].bestQuality)
        assertNull(rows[3].bestBitrate)
    }
}
