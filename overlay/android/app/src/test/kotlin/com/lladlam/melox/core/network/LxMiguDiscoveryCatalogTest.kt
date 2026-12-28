package com.lladlam.melox.core.network

import com.lladlam.melox.core.music.model.MusicResourceId
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

class LxMiguDiscoveryCatalogTest {
    private fun client(seen: MutableList<Request>, body: (Request) -> String) =
        OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            seen.add(request)
            assertNull(request.header("Cookie"))
            assertNull(request.header("Authorization"))
            assertTrue(request.url.isHttps)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body(request).toResponseBody()).build()
        }.build()

    @Test fun tagAndBothPlaylistTemplatesUseOriginalMiguIds() = runBlocking {
        val seen = CopyOnWriteArrayList<Request>()
        val catalog = LxMiguDiscoveryCatalog(client(seen) { req ->
            when {
                req.url.encodedPath.contains("taglist") -> """{"code":"000000","data":[{"content":[{"texts":["Sample","42"]}]},{"header":{"title":"Style"},"content":[{"texts":["Other","43"]}]}]}"""
                req.url.encodedPath.contains("listbytag") -> """{"code":"000000","data":{"contentItemList":[{},{"itemList":[{"logEvent":{"contentId":123},"title":"List","imageUrl":"/cover"}]}]}}"""
                req.url.queryParameter("pageNo") == "2" -> """{"code":"000000","data":{"contents":[]}}"""
                else -> """{"code":"000000","data":{"contents":[{"contents":[{"resType":"2021","resId":123,"txt":"List","img":"/cover"},{"resType":"2021","resId":123,"txt":"List"}]}]}}"""
            }
        })
        assertEquals(listOf("42", "43"), catalog.categories().map { it.id })
        val recommended = catalog.playlists(1)
        assertEquals(MusicResourceId(LxMiguCatalog.source, "123"), recommended.items.single().id)
        assertTrue(recommended.hasMore)
        assertNull(recommended.total)
        assertFalse(catalog.playlists(2).hasMore)
        val tagged = catalog.playlists(3, "42")
        assertEquals("123", tagged.items.single().id.value)
        assertEquals("3", seen.last().url.queryParameter("pageNumber"))
        assertEquals("42", seen.last().url.queryParameter("tagId"))
    }

    @Test fun overlappingUpstreamPagesRetainOnlyNovelCardsWithoutLosingContinuation() = runBlocking {
        val seen = CopyOnWriteArrayList<Request>()
        val catalog = LxMiguDiscoveryCatalog(client(seen) { req ->
            if (req.url.queryParameter("pageNo") == "1")
                """{"code":"000000","data":{"contents":[{"resType":"2021","resId":1,"txt":"A"},{"resType":"2021","resId":2,"txt":"B"}]}}"""
            else
                """{"code":"000000","data":{"contents":[{"resType":"2021","resId":2,"txt":"B"},{"resType":"2021","resId":3,"txt":"C"}]}}"""
        })
        val first = catalog.playlists(1)
        val next = catalog.playlists(2, seenIds = first.items.map { it.id }.toSet())
        assertEquals(listOf("3"), next.items.map { it.id.value })
        assertTrue(next.hasMore)
    }

    @Test fun playlistDetailAndRankingReturnMetadataWithoutFetchingMedia() = runBlocking {
        val seen = CopyOnWriteArrayList<Request>()
        val catalog = LxMiguDiscoveryCatalog(client(seen) { req ->
            when {
                req.url.encodedPath.contains("/playlist/song/") -> """{"code":"000000","data":{"totalCount":2,"songList":[{"songId":"1","copyrightId":"A","songName":"Sample","duration":180,"singerList":[{"id":"7","name":"Artist"}]}]}}"""
                req.url.encodedPath.contains("/playlist/") -> """{"code":"000000","data":{"title":"Sample List","ownerName":"Creator","imgItem":{"img":"/cover"}}}"""
                else -> """{"code":"000000","columnInfo":{"contents":[{"objectInfo":{"songId":"1","copyrightId":"A","songName":"Sample","length":"03:00"}},{"objectInfo":{"songId":"2","copyrightId":"B","songName":"Second"}}]}}"""
            }
        })
        val playlist = catalog.playlistDetail(MusicResourceId(LxMiguCatalog.source, "123"), 1, 1)
        assertEquals("Sample List", playlist.summary.title)
        assertEquals("1.A", playlist.tracks.single().id.value)
        assertEquals("7", playlist.tracks.single().artists.single().id?.value)
        assertEquals(true, playlist.hasMore)
        assertEquals(2L, playlist.total)
        assertEquals(10, catalog.rankings().size)
        val rankingId = catalog.rankings().first().id
        val first = catalog.rankingTracks(rankingId, 1, 1)
        val second = catalog.rankingTracks(rankingId, 2, 1)
        assertEquals(180_000L, first.items.single().durationMs)
        assertTrue(first.hasMore)
        assertEquals("2.B", second.items.single().id.value)
        assertFalse(second.hasMore)
        assertTrue(seen.all { it.url.host in setOf("app.c.nf.migu.cn", "c.musicapp.migu.cn") })
    }

    @Test fun businessFailureAndMalformedSuccessAreNotEmptyCatalogs() {
        for (body in listOf("""{"code":"999999"}""", """{"code":"000000","data":{}}""")) {
            val catalog = LxMiguDiscoveryCatalog(client(CopyOnWriteArrayList()) { body })
            assertThrows(IOException::class.java) { runBlocking { catalog.playlists(1) } }
        }
    }
}
