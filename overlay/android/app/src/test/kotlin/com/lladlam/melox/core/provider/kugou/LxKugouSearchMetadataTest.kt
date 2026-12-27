package com.lladlam.melox.core.provider.kugou

import com.lladlam.melox.core.music.model.*
import com.lladlam.melox.core.network.lxSearchRequest
import com.lladlam.melox.core.network.lxSearchRows
import com.lladlam.melox.core.provider.lxuser.buildLxMusicInfo
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LxKugouSearchMetadataTest {
    private val api = KugouApiClient(sessionProvider = { error("Parser must not read account state") },
        httpClient = OkHttpClient())

    @Test fun publicRequestAndGroupedCardsRemainIndependent() {
        val request = lxSearchRequest("kg", "test", 2, 30)
        assertEquals("0", request.url.queryParameter("privilege_filter"))
        assertNull(request.header("Cookie"))

        val parent = JSONObject("""{
            "SongName":"Parent","MixSongID":0,"Grp":[{
                "SongName":"Child","FileHash":"CHILD","AlbumName":"Child album","MixSongID":77,
                "HQFileHash":"CHILD_HQ","HQFileSize":9000
            }]
        }""")
        assertEquals("", kugouFirstString(parent, "FileHash"))
        assertEquals(-1L, kugouFirstLong(parent, "MixSongID"))
        assertTrue(lxKugouQualityVariants(parent).isEmpty())

        val (rows, total, count) = lxSearchRows("kg", JSONObject(
            """{"data":{"total":4,"lists":[${parent}]}}"""
        ))
        assertEquals(4L, total)
        assertEquals(1, count)
        assertEquals(2, rows.size)
        assertFalse(rows[0].has("Grp"))
        assertNull(api.parseSearchTrack(rows[0]))
        assertEquals("Child album", api.parseSearchTrack(rows[1])?.album?.name)
    }

    @Test fun skipsPlaceholderIdsAndDecodesAlbumNameWithoutMixingSongIdentity() {
        val song = requireNotNull(api.parseSearchTrack(JSONObject(
            """{"FileHash":"DEMO","SongName":"Example","SingerName":"Artist",
                "AlbumName":"<em>专辑</em> &amp; &#39;A&#x42;&#39;",
                "Audioid":19,"MixSongID":0,"AlbumAudioID":"42","AlbumID":"99"}"""
        )))
        val kg = song.providerMetadata as ProviderTrackMetadata.Kugou
        assertEquals("专辑 & 'AB'", song.album?.name)
        assertEquals(42L, kg.albumAudioId)
        assertEquals(19L, kg.audioId)
        assertEquals("DEMO", kg.hash)
        assertEquals(42L, buildLxMusicInfo(song, "kg", "128k")["albumAudioId"])

        val noAlbumAudioId = requireNotNull(api.parseSearchTrack(JSONObject(
            """{"FileHash":"OTHER","SongName":"Example","SingerName":"Artist","Audioid":55,"MixSongID":0}"""
        )))
        val other = noAlbumAudioId.providerMetadata as ProviderTrackMetadata.Kugou
        assertNull(other.albumAudioId)
        assertEquals(55L, other.audioId)
    }

    @Test fun advertisedQualityVariantsSurviveJsonAndLocatorAndReachScriptContract() {
        val song = requireNotNull(api.parseSearchTrack(JSONObject("""{
            "FileHash":"BASE","FileSize":1048576,"SongName":"Example","SingerName":"Artist",
            "HQFileHash":"HIGH","HQFileSize":2097152,"SQFileHash":"LOSSLESS","SQFileSize":3145728,
            "ResFileHash":"RES","ResFileSize":4194304,"Audioid":10,"MixSongID":20
        }""")))
        val original = song.providerMetadata as ProviderTrackMetadata.Kugou
        assertEquals(listOf("128k", "320k", "flac", "flac24bit"), original.qualityVariants.keys.toList())
        assertEquals(AudioQualityTier.HiResolution, song.bestQuality)

        val restored = requireNotNull(MeloXTrackJson.decode(MeloXTrackJson.encode(song)))
        assertEquals(original, restored.providerMetadata)
        val params = mutableMapOf<String, String>()
        requireNotNull(kugouLocator.writer).append(restored) { key, value -> params[key] = value }
        assertEquals(original, kugouLocator.decode(song.id.value, params::get))

        val info = buildLxMusicInfo(restored, "kg", "flac24bit")
        assertEquals("10", info["songmid"])
        assertEquals(20L, info["albumAudioId"])
        assertEquals("BASE", info["hash"])
        val types = info["types"] as List<*>
        val byQuality = info["_types"] as Map<*, *>
        assertEquals(listOf("128k", "320k", "flac", "flac24bit"), types.map { (it as Map<*, *>)["type"] })
        assertEquals(mapOf("hash" to "HIGH", "size" to "2.00 MiB"), byQuality["320k"])
        assertEquals("LOSSLESS", (byQuality["flac"] as Map<*, *>)["hash"])
        assertEquals("RES", (byQuality["flac24bit"] as Map<*, *>)["hash"])

        val incomplete = lxKugouQualityVariants(JSONObject(
            """{"FileHash":"BASE","FileSize":100,"HQFileHash":"UNAVAILABLE","HQFileSize":0,
                "SQFileHash":null,"SQFileSize":500}"""
        ))
        assertEquals(setOf("128k"), incomplete.keys)
    }
}
