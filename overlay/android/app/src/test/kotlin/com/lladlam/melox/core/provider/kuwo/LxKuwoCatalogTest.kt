package com.lladlam.melox.core.provider.kuwo

import com.lladlam.melox.core.music.model.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import okhttp3.ResponseBody.Companion.toResponseBody

class LxKuwoCatalogTest {
    @Test fun tagKindsHaveSeparateIdentitiesAndDoNotShadowBuiltins() {
        val body = JSONObject("""{"data":[{"data":[{"name":"A","digest":"10000","id":1},
            {"name":"B","digest":43,"id":1},{"name":"排行榜","digest":43,"id":2},
            {"name":"A","digest":43,"id":3},{"name":"C","digest":4,"id":5}]}]}""")
        assertEquals(mapOf("A" to 1L, "B" to -1L), kwTags(body))
    }
    @Test fun albumPageUsesZeroBasedOffsetAndKeepsSource() {
        val url = kwWindow("https://search.kuwo.cn/r.s", 3, 25).build()
        assertEquals("2", url.queryParameter("pn"))
        assertEquals("25", url.queryParameter("rn"))
        val album = MusicAlbumSummary(MusicResourceId(MusicSource.Kuwo, "9"), "demo")
        val tracks = kwTracks(JSONObject("""{"musiclist":[{},{"id":"MUSIC_42","name":"A"}]}"""), album)
        assertEquals("MUSIC_42", tracks.single().getString("MUSICRID"))
        assertEquals("9", tracks.single().getString("ALBUMID"))
        assertThrows(IllegalArgumentException::class.java) { kwId("-1") }
    }
    @Test fun publicPlaylistsDoNotCollideWithPrivateIdsOrAlbums() {
        val rows = org.json.JSONArray("""[{"digest":13,"id":9,"name":"album"},{"digest":8,"id":9,"name":"playlist"}]""")
        val page = kwPlaylistPage(rows, 1, 2, 3)
        assertTrue(page.hasMore)
        assertEquals("lx-kw-playlist:9", page.items.single().id.value)
        assertEquals(false, page.items.single().isEditable)
        val tracks = kwTracks(JSONObject("""{"musiclist":[{"id":1},{"id":1}]}"""))
        assertEquals(2, tracks.size)
    }
    @Test fun mapsKwSearchResultsAndPagination() {
        val data = JSONObject("""{"TOTAL":"3","abslist":[{"albumid":5,"name":"album","songnum":12}]}""")
        val result = kwResults(data, 2, 1, ::kwAlbumRow)
        assertTrue(result.hasMore)
        assertEquals("5", result.items.single().id.value)
        assertEquals(12L, result.items.single().trackCount)
        assertNull(kwArtistRow(data.getJSONArray("abslist").getJSONObject(0)))
        val row = JSONObject("""{"playlistid":"77","nickname":"author","name":"list"}""")
        assertEquals("author", kwPlaylistPage(org.json.JSONArray().put(row), 1, 10, 1L).items.single().creatorName)
    }
    @Test fun nodeAndDirectPlaylistWithSameIdStayDistinct() = kotlinx.coroutines.runBlocking {
        val rows = org.json.JSONArray("""[{"digest":5,"id":9,"name":"A"},{"digest":8,"id":9,"name":"B"}]""")
        val items = kwPlaylistPage(rows, 1, 2, 2).items
        assertNotEquals(items.first().id, items.last().id)
        val resolved = kwPlaylistId(items.first().id.value) {
            assertEquals("9", it)
            JSONObject("""{"child":[{"sourceid":42}]}""")
        }
        assertEquals("42", resolved)
        assertEquals("9", kwPlaylistId(items.last().id.value) { error("direct ID") })
    }
    @Test fun publicPlaylistUsesLxVersionOnEveryPage() = kotlinx.coroutines.runBlocking {
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val url = request.url
            assertEquals("nplserver.kuwo.cn", url.host)
            assertEquals("MUSIC_9.0.5.0_W1", url.queryParameter("vipver"))
            assertEquals("42", url.queryParameter("pid"))
            assertEquals("1", url.queryParameter("rn"))
            assertNull(request.header("Cookie"))
            val track = if (url.queryParameter("pn") == "0") 8 else 9
            okhttp3.Response.Builder().request(request).code(200).message("OK")
                .protocol(okhttp3.Protocol.HTTP_1_1)
                .body("""{"result":"ok","total":2,"musiclist":[{"id":$track,"name":"Test"}]}""".toResponseBody()).build()
        }.build()
        val catalog = LxKuwoCatalog(http) {
            MusicTrack(MusicResourceId(MusicSource.Kuwo, it.getString("MUSICRID")), "Test", emptyList())
        }
        val row = MusicPlaylistSummary(MusicResourceId(MusicSource.Kuwo, KW_PUBLIC + "42"), "Public")
        val first = catalog.playlist(row, 1, 1)
        val second = catalog.playlist(row, 2, 1)
        assertEquals("MUSIC_8", first.tracks.single().id.value)
        assertEquals(true, first.hasMore)
        assertEquals("MUSIC_9", second.tracks.single().id.value)
        assertEquals(false, second.hasMore)
    }
    @Test fun recommendationsUseGuestIdentityAndSkipZeroLimit() = kotlinx.coroutines.runBlocking {
        var calls = 0
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            val request = chain.request()
            assertEquals("0", request.url.queryParameter("loginUid"))
            assertEquals("0", request.url.queryParameter("loginSid"))
            assertEquals("1", request.url.queryParameter("rn"))
            assertNull(request.header("Cookie"))
            okhttp3.Response.Builder().request(request).code(200).message("OK")
                .protocol(okhttp3.Protocol.HTTP_1_1)
                .body("""{"data":{"total":2,"data":[{"id":42,"name":"A"},{"id":43,"name":"B"}]}}""".toResponseBody()).build()
        }.build()
        val catalog = LxKuwoCatalog(http) { null }
        assertTrue(catalog.home(0).recommendedPlaylists.isEmpty())
        assertEquals("lx-kw-playlist:42", catalog.home(1).recommendedPlaylists.single().id.value)
        assertEquals(1, calls)
    }
    @Test fun rejectAccountRowsBeforeAnyGuestRequest() {
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { error("unexpected guest request") }.build()
        val client = LxKuwoCatalog(http) { null }
        val row = MusicPlaylistSummary(MusicResourceId(MusicSource.Kuwo, KW_PUBLIC + "8"), "A")
        for (privateRow in listOf(row.copy(privateCollectionId = "8"), row.copy(playlistWriteScope = "grant"),
            row.copy(privateLibraryScope = "user"), row.copy(isEditable = true))) {
            assertThrows(IllegalArgumentException::class.java) {
                kotlinx.coroutines.runBlocking { client.playlist(privateRow, 1, 30) }
            }
        }
        assertFalse(com.lladlam.melox.core.provider.qqmusic.qqGuestClient(http).followSslRedirects)
    }
    @Test fun artistUsesSourceIdAndZeroBasedPages() = kotlinx.coroutines.runBlocking {
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            assertEquals("artist2music", url.queryParameter("stype"))
            assertEquals("29", url.queryParameter("artistid"))
            assertEquals("1", url.queryParameter("pn"))
            assertEquals("2", url.queryParameter("rn"))
            okhttp3.Response.Builder().request(chain.request()).code(200).message("OK")
                .protocol(okhttp3.Protocol.HTTP_1_1)
                .body("""{"total":"3","musiclist":[{"id":8,"artistid":29,"name":"B"}]}""".toResponseBody()).build()
        }.build()
        val catalog = LxKuwoCatalog(http) {
            assertEquals("29", it.getString("ARTISTID"))
            MusicTrack(MusicResourceId(MusicSource.Kuwo, it.getString("MUSICRID")), "B", emptyList())
        }
        val artist = requireNotNull(kwArtistRow(JSONObject("""{"ARTISTID":"29","NAME":"Artist"}""")))
        val detail = catalog.artist(artist, 2, 2)
        assertEquals("MUSIC_8", detail.tracks.single().id.value)
        assertEquals(3L, detail.totalTracks)
        assertEquals(false, detail.hasMore)
    }
    @Test fun rankingAndNewSongsUseIndependentPages() = kotlinx.coroutines.runBlocking {
        assertEquals("17", kwCharts(2, 1).items.single().id.value)
        assertTrue(kwCharts(Int.MAX_VALUE, 10).items.isEmpty())
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            if (url.host == "wapi.kuwo.cn") throw java.io.IOException("offline")
            assertEquals("17", url.queryParameter("id"))
            assertEquals("0", url.queryParameter("pn"))
            assertEquals("1", url.queryParameter("rn"))
            okhttp3.Response.Builder().request(chain.request()).code(200).message("OK")
                .protocol(okhttp3.Protocol.HTTP_1_1)
                .body("""{"num":"2","musiclist":[{"id":8,"song_duration":"103"}]}""".toResponseBody()).build()
        }.build()
        val catalog = LxKuwoCatalog(http) {
            assertEquals("103", it.getString("DURATION"))
            MusicTrack(MusicResourceId(MusicSource.Kuwo, "8"), "B", emptyList())
        }
        val feed = catalog.home(10, 1, 4)
        assertTrue(feed.recommendedPlaylists.isEmpty())
        assertEquals(4, feed.rankings.size)
        assertEquals("8", feed.newSongs.single().id.value)
        assertTrue(catalog.chart(feed.rankings[1], 1, 1).hasMore)
    }
    @Test fun repeatedDiscoveryRowsUseIdentityWhileRawPageWidthIsPreserved() {
        val albums = JSONObject("""{"abslist":[{"albumid":5,"name":"first"},{"albumid":5,"name":"duplicate"}]}""")
        val result = kwResults(albums, 1, 2, ::kwAlbumRow)
        assertEquals(listOf("first"), result.items.map { it.title })
        assertTrue(result.hasMore)
        val lists = org.json.JSONArray("""[{"digest":8,"id":9,"name":"first"},{"digest":8,"id":9,"name":"duplicate"}]""")
        assertEquals(1, kwPlaylistPage(lists, 1, 2, -1).items.size)
        assertTrue(kwPlaylistPage(lists, 1, 2, -1).hasMore)
    }
    @Test fun playlistSearchToleratesZeroResultsWithoutAbslist() = kotlinx.coroutines.runBlocking {
        // KuwoProvider.searchPlaylists reads abslist through kwSearchRows exactly like albums and artists.
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            okhttp3.Response.Builder().request(chain.request()).code(200).message("OK")
                .protocol(okhttp3.Protocol.HTTP_1_1)
                .body("""{"SHOW":0,"TOTAL":0}""".toResponseBody()).build()
        }.build()
        val data = LxKuwoCatalog(http) { null }.search("playlist", "没有这个歌单", 1, 30)
        val page = kwPlaylistPage(kwSearchRows(data), 1, 30, data.optLong("TOTAL", -1L))
        assertTrue(page.items.isEmpty())
        assertFalse(page.hasMore)
        assertEquals(0L, page.total)
    }
}
