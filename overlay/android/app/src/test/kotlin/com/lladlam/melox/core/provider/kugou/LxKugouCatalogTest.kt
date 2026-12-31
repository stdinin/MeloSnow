package com.lladlam.melox.core.provider.kugou

import com.lladlam.melox.core.music.model.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import okhttp3.ResponseBody.Companion.toResponseBody

class LxKugouCatalogTest {
    private val id = MusicResourceId(MusicSource.Kugou, "23")
    @Test fun chartsFilterDuplicatesBeforePaging() {
        val data = JSONObject("""{"info":[{"rankid":1,"rankname":"A"},{"rankid":1,"rankname":"A"},{"rankid":2,"rankname":"B","isvol":0},{"rankid":23,"rankname":"C"}]}""")
        val page = kgCharts(data, 2, 1)
        assertEquals(id, page.items.single().id)
        assertFalse(page.hasMore)
        assertTrue(kgCharts(data, Int.MAX_VALUE, 2).items.isEmpty())
        val url = kgCollectionUrl("rank", id, 2, 30)
        assertEquals("23", url.queryParameter("rankid"))
        assertEquals("2", url.queryParameter("page"))
        assertThrows(IllegalArgumentException::class.java) {
            kgCollectionUrl("rank", MusicResourceId(MusicSource.QQMusic, "23"), 2, 30)
        }
    }
    @Test fun albumUsesItsOwnIdentifier() {
        val url = kgCollectionUrl("album", id, 3, 50)
        assertEquals("23", url.queryParameter("albumid"))
        assertEquals("3", url.queryParameter("page"))
        assertEquals("50", url.queryParameter("pagesize"))
        assertNull(url.queryParameter("rankid"))
    }
    @Test fun singerUsesItsOwnIdentifier() {
        val url = kgCollectionUrl("singer", id, 3, 50)
        assertEquals("23", url.queryParameter("singerid"))
        assertEquals("3", url.queryParameter("page"))
        assertEquals("50", url.queryParameter("pagesize"))
        assertNull(url.queryParameter("rankid"))
    }
    @Test fun publicSpecialRejectsPrivateIdentifiers() {
        val rows = org.json.JSONArray("""[{"specialid":23,"specialname":"A"},{"specialid":23,"specialname":"B"}]""")
        val row = kgSpecials(rows).single()
        assertEquals(23L, kgPublicId(row))
        assertThrows(IllegalArgumentException::class.java) { kgPublicId(row.copy(id = id)) }
        assertThrows(IllegalArgumentException::class.java) { kgPublicId(row.copy(privateLibraryScope = "account")) }
        assertThrows(IllegalArgumentException::class.java) { kgPublicId(row.copy(playlistWriteScope = "grant")) }

    }
    @Test fun homeRetainsPublicListsWhenRankingsFail() = kotlinx.coroutines.runBlocking {
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertNull(request.header("Cookie"))
            if (request.url.encodedPath.endsWith("/rank/list")) throw java.io.IOException("offline")
            assertEquals("/yueku/v9/special/getSpecial", request.url.encodedPath)
            okhttp3.Response.Builder().request(request).code(200).message("OK")
                .protocol(okhttp3.Protocol.HTTP_1_1)
                .body("""{"status":1,"special_db":[{"specialid":23,"specialname":"A"}]}""".toResponseBody()).build()
        }.build()
        val result = LxKugouCatalog(http) { null }.home(1, 0, 10)
        assertEquals(23L, kgPublicId(result.recommendedPlaylists.single()))
        assertTrue(result.rankings.isEmpty())
        assertTrue(result.newSongs.isEmpty())
    }
    @Test fun specialTagsDoNotShadowExistingSections() = kotlinx.coroutines.runBlocking {
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            val body = if (url.queryParameter("is_smarty") == "1") {
                """{"status":1,"data":{"tagids":{"a":{"data":[{"id":9,"name":"摇滚"},{"id":8,"name":"摇滚"},{"id":6,"name":"排行榜"}]}}}}"""
            } else {
                assertEquals("9", url.queryParameter("c"))
                assertEquals("2", url.queryParameter("p"))
                """{"status":1,"special_db":[{"specialid":26,"specialname":"B"}]}"""
            }
            okhttp3.Response.Builder().request(chain.request()).code(200).message("OK")
                .protocol(okhttp3.Protocol.HTTP_1_1).body(body.toResponseBody()).build()
        }.build()
        val catalog = LxKugouCatalog(http) { null }
        assertEquals(mapOf("摇滚" to 9L), catalog.categories())
        assertEquals(26L, kgPublicId(catalog.specials(9, page = 2).items.single()))
    }
    @Test fun albumSearchKeepsWirePageAndNeverConsultsAUser() = kotlinx.coroutines.runBlocking {
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            assertEquals("/api/v3/search/album", url.encodedPath)
            assertEquals("A & B", url.queryParameter("keyword"))
            assertEquals("2", url.queryParameter("page"))
            assertNull(chain.request().header("Cookie"))
            val body = """{"data":{"info":[{"albumid":12,"albumname":"name"},{"albumid":12}],"total":6}}"""
            okhttp3.Response.Builder().request(chain.request()).code(200).message("OK")
                .protocol(okhttp3.Protocol.HTTP_1_1).body(body.toResponseBody()).build()
        }.build()
        val catalog = LxKugouCatalog(http) { null }
        val parser = KugouCatalogClient({ error("must not read account") }, http)
        val result = catalog.albums(" A & B ", 2, 2, parser::parseAlbum)
        assertEquals("12", result.items.single().id.value)
        assertEquals("name", result.items.single().title)
        assertTrue(result.hasMore)
    }
    @Test fun singerSearchDoesNotRepeatTheFirstPage() = kotlinx.coroutines.runBlocking {
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            assertEquals("mobiles.kugou.com", url.host)
            assertEquals("/api/v3/search/singer", url.encodedPath)
            assertEquals("1", url.queryParameter("page"))
            val body = """{"status":1,"data":[{"singerid":7,"singername":"A"},{"singerid":7,"singername":"A"},{"singerid":9,"singername":"B"}]}"""
            okhttp3.Response.Builder().request(chain.request()).code(200).message("OK")
                .protocol(okhttp3.Protocol.HTTP_1_1).body(body.toResponseBody()).build()
        }.build()
        val catalog = LxKugouCatalog(http) { null }
        val parser = KugouCatalogClient({ error("must not read account") }, http)
        val page = catalog.artists("artist", 2, 1, parser::parseArtist)
        assertEquals("9", page.items.single().id.value)
        assertEquals(2L, page.total)
        assertFalse(page.hasMore)
        assertTrue(catalog.artists("artist", 3, 1, parser::parseArtist).items.isEmpty())
    }

    @Test fun publicPlaylistReadsTheRequestedWirePageAndPreservesTracks() = kotlinx.coroutines.runBlocking {
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("https", request.url.scheme)
            assertEquals("mobiles.kugou.com", request.url.host)
            assertEquals("/api/v3/special/song", request.url.encodedPath)
            assertEquals("23", request.url.queryParameter("specialid"))
            assertEquals("2", request.url.queryParameter("page"))
            assertEquals("2", request.url.queryParameter("pagesize"))
            assertNull(request.header("Cookie"))
            val rows = """{"status":1,"errcode":0,"data":{"total":5,"info":[
                {"hash":"ABC","filename":"Artist - Song","album_audio_id":10,"duration":218},
                {"hash":"ABC","filename":"Artist - Song","album_audio_id":10,"duration":218}
            ]}}"""
            okhttp3.Response.Builder().request(request).code(200).message("OK")
                .protocol(okhttp3.Protocol.HTTP_1_1).body(rows.toResponseBody()).build()
        }.build()
        val catalog = LxKugouCatalog(http) { row ->
            val hash = row.getString("hash")
            MusicTrack(
                id = MusicResourceId(MusicSource.Kugou, hash),
                title = "Song",
                artists = listOf(MusicArtistRef(name = "Artist")),
                providerMetadata = ProviderTrackMetadata.Kugou(hash, row.getLong("album_audio_id")),
            )
        }
        val playlist = MusicPlaylistSummary(MusicResourceId(MusicSource.Kugou, KG_PUBLIC + "23"), "Fixture")
        val page = catalog.playlist(playlist, page = 2, size = 2)
        assertEquals(playlist.id, page.summary.id)
        assertEquals(listOf("ABC", "ABC"), page.tracks.map { it.id.value })
        assertEquals(5L, page.total)
        assertEquals(true, page.hasMore)
        assertTrue(page.preservesRepeatedTracks)
        assertEquals(10L, (page.tracks.first().providerMetadata as ProviderTrackMetadata.Kugou).albumAudioId)
    }
}
