package com.lladlam.melox.core.provider.migu

import com.lladlam.melox.core.music.model.MusicPlaylistSummary
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.provider.MusicProviderRegistry
import com.lladlam.melox.core.music.provider.loadAllPlaylistTracks
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class MiguDiscoveryProviderTest {
    @Test
    fun recommendationsAndTagsUseSeparateAnonymousEndpoints() = runBlocking {
        val provider = provider { request ->
            assertNull(request.header("Cookie"))
            assertNull(request.header("Authorization"))
            when (request.url.encodedPath) {
                "/pc/bmw/page-data/playlist-square-recommend/v1.0" -> {
                    assertEquals("1", request.url.queryParameter("pageNo"))
                    """{"contents":[{"contents":[
                        {"resType":"2021","resId":"23","txt":"Synthetic collection","img":"//example.test/c.jpg"},
                        {"resType":"2021","resId":23,"txt":"Duplicate"},
                        {"resType":"1000","resId":99,"txt":"Not a collection"}
                    ]}]}"""
                }
                "/pc/v1.0/template/musiclistplaza-taglist/release" ->
                    """[{"content":[{"texts":["Popular","7"]},{"texts":["",8]}]},
                        {"content":[{"texts":["Duplicate id",7]},{"texts":["Folk",9]}]}]"""
                "/pc/v1.0/template/musiclistplaza-listbytag/release" -> {
                    assertEquals("7", request.url.queryParameter("tagId"))
                    assertEquals("2", request.url.queryParameter("pageNumber"))
                    """{"contentItemList":[{},{"itemList":[{"logEvent":{"contentId":"62"},"title":"Tagged"}]}]}"""
                }
                else -> error(request.url)
            }
        }
        val feed = provider.homeFeed(30, 0, 0)
        assertEquals("23", feed.recommendedPlaylists.single().id.value)
        assertEquals("https://example.test/c.jpg", feed.recommendedPlaylists.single().artworkUrl)
        assertEquals(mapOf("Popular" to 7L, "Folk" to 9L), provider.categories())
        assertEquals("62", provider.discoveryPlaylistPage(7, 2).items.single().id.value)
        val registry = MusicProviderRegistry(emptyList(), publicCatalogProviders = mapOf(provider.sourceId to provider))
        assertSame(provider, registry[provider.sourceId])
        assertTrue(registry.providers.isEmpty())
        assertTrue(registry.enabledDynamicProviders().isEmpty())
    }

    @Test
    fun detailRoutesThroughExistingPlaylistPaginationAndKeepsLxTrackIdentity() = runBlocking {
        fun song(id: Int) = """{"songId":"s$id","copyrightId":"c$id","name":"Synthetic $id",
            "singerList":[{"name":"Fixture Artist"}],"duration":121}"""
        val provider = provider { request ->
            assertEquals("42", request.url.queryParameter("playlistId"))
            when (request.url.host) {
                "c.musicapp.migu.cn" -> """{"title":"Detail title","summary":"Synthetic","ownerName":"Fixture"}"""
                "app.c.nf.migu.cn" -> {
                    assertEquals("30", request.url.queryParameter("pageSize"))
                    val songs = when (request.url.queryParameter("pageNo")) {
                        "1" -> "${song(1)},${song(2)}"
                        "2" -> "${song(2)},${song(3)}"
                        else -> error(request.url)
                    }
                    """{"totalCount":31,"songList":[$songs]}"""
                }
                else -> error(request.url)
            }
        }
        val playlist = MusicPlaylistSummary(MusicResourceId(provider.sourceId, "42"), "Card")
        val detail = provider.loadAllPlaylistTracks(playlist)
        assertEquals("Detail title", detail.summary.title)
        assertEquals(listOf("s1.c1", "s2.c2", "s3.c3"), detail.tracks.map { it.id.value })
        assertEquals("Fixture Artist", detail.tracks.first().artistText)
        assertEquals(121_000L, detail.tracks.first().durationMs)
        assertEquals(false, detail.hasMore)
    }

    @Test
    fun emptyPageAndFailureAreDifferentAndPrivateIdsNeverReachTransport() = runBlocking {
        var calls = 0
        val provider = provider { request ->
            calls++
            if (request.url.queryParameter("pageNo") == "2") return@provider """{"contents":[]}"""
            throw IOException("fixture failure")
        }
        assertFalse(provider.playlists(2, 30).hasMore)
        assertTrue(runCatching { provider.playlists(1, 30) }.exceptionOrNull() is IOException)
        val private = MusicPlaylistSummary(MusicResourceId(provider.sourceId, "1"), "Private", privateLibraryScope = "fixture")
        assertTrue(runCatching { provider.playlistDetail(private, 1, 30) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(2, calls)
    }

    @Test
    fun ranksAreLocalAndChartSongsUseLegacyMiguMetadataWithoutRepeatingTheRequest() = runBlocking {
        var requests = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests++
            assertEquals("27553319", request.url.queryParameter("columnId"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body("""{"code":"000000","columnInfo":{"contents":[{"objectInfo":{
                    "songId":"chart1","copyrightId":"fixture1","songName":"Chart Fixture","length":"02:15",
                    "artists":[{"name":"Chart Artist"}],"albumImgs":[{"img":"https://example.test/a.jpg"}],
                    "newRateFormats":[{"formatType":"SQ","androidSize":12345}]
                }}]}}""".toResponseBody()).build()
        }.build()
        val catalog = MiguDiscoveryProvider(client)
        assertEquals(10, catalog.rankings(1, 30).items.size)
        assertEquals(2, catalog.rankings(5, 2).items.size)
        assertEquals(0, requests)
        val chart = catalog.rankings(1, 30).items.first()
        val result = catalog.rankingTracks(chart, 1, 1)
        val track = result.items.single()
        assertEquals("chart1.fixture1", track.id.value)
        assertEquals(135_000L, track.durationMs)
        assertEquals("Chart Artist", track.artistText)
        assertEquals(com.lladlam.melox.core.music.model.AudioQualityTier.Lossless, track.bestQuality)
        assertFalse(result.hasMore)
        assertTrue(catalog.rankingTracks(chart, 2, 1).items.isEmpty())
        assertEquals(1, requests)
    }

    @Test
    fun playlistDetailSurvivesMetadataHostFailureAndTagListHandlesShortSections() = runBlocking {
        val provider = MiguDiscoveryProvider(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            if (request.url.host == "c.musicapp.migu.cn") {
                throw IOException("metadata host timeout")
            }
            val body = when (request.url.encodedPath) {
                "/pc/v1.0/template/musiclistplaza-listbytag/release" ->
                    """{"code":"000000","data":{"contentItemList":[{"onlyHeader":true}]}}"""
                "/MIGUM2.0/v1.0/content/querycontentbyId.do" ->
                    """{"code":"000000","columnInfo":{}}"""
                "/MIGUM3.0/resource/playlist/song/v2.0" ->
                    """{"code":"000000","data":{"totalCount":1,"songList":[{"songId":"s9","copyrightId":"c9","name":"Resilient Track","singerList":[{"name":"Artist"}],"duration":180}]}}"""
                else -> error("Unexpected URL: ${request.url}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build())

        val shortPage = provider.discoveryPlaylistPage(7L, 1)
        assertTrue(shortPage.items.isEmpty())
        assertFalse(shortPage.hasMore)

        val emptyChart = provider.rankingTracks(provider.chartCatalog.first(), 1, 20)
        assertTrue(emptyChart.items.isEmpty())
        assertFalse(emptyChart.hasMore)

        val playlist = MusicPlaylistSummary(MusicResourceId(provider.sourceId, "42"), "Fallback Card Title")
        val detail = provider.playlistDetail(playlist, 1, 30)
        assertEquals("Fallback Card Title", detail.summary.title)
        assertEquals(listOf("s9.c9"), detail.tracks.map { it.id.value })
    }

    private fun provider(response: (Request) -> String): MiguDiscoveryProvider =
        MiguDiscoveryProvider(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body("""{"code":"000000","data":${response(request)}}""".toResponseBody()).build()
        }.build())
}
