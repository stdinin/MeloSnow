package com.lladlam.melox.core.provider.kugou

import com.lladlam.melox.core.music.model.MusicAlbumSummary
import com.lladlam.melox.core.music.model.MusicArtistSummary
import com.lladlam.melox.core.music.model.MusicPlaylistSummary
import com.lladlam.melox.core.music.model.MusicRankingSummary
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.provider.PagedPlaylistDiscovery
import com.lladlam.melox.core.music.provider.PlaylistCatalogCapability
import com.lladlam.melox.core.music.provider.RankingCatalogCapability
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class LxKugouLiteDiscoveryTest {
    @Test
    fun kugouLitePublicDiscoveryIsAnonymousAndTagsKugouLiteIds() = runBlocking {
        var sessionReads = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertNull(request.header("Cookie"))
            assertNull(request.header("Authorization"))
            val body = when (request.url.encodedPath) {
                "/yueku/v9/special/getSpecial" -> if (request.url.queryParameter("is_smarty") == "1") {
                    """{"status":1,"data":{"tagids":{"style":{"data":[{"id":15,"name":"轻音乐"}]}}}}"""
                } else {
                    val page = request.url.queryParameter("p")
                    val cat = request.url.queryParameter("c")
                    if (cat == "15" && page == "2") {
                        """{"status":1,"special_db":[{"specialid":502,"specialname":"Lite Cat P2"}]}"""
                    } else {
                        """{"status":1,"special_db":[{"specialid":501,"specialname":"Lite Rec P1"}]}"""
                    }
                }
                "/api/v5/rank/list" ->
                    """{"status":1,"data":{"info":[{"rankid":6666,"rankname":"酷狗飙升榜","isvol":1}]}}"""
                "/api/v3/rank/song" ->
                    """{"status":1,"data":{"total":1,"info":[{"hash":"AABB11","filename":"Singer A - Rank Song","duration":180,"album_id":"901"}]}}"""
                "/api/v3/album/song" -> {
                    assertEquals("901", request.url.queryParameter("albumid"))
                    """{"status":1,"data":{"total":1,"info":[{"hash":"CCDD22","filename":"Singer A - Album Song","duration":200}]}}"""
                }
                "/api/v5/singer/song" -> {
                    assertEquals("707", request.url.queryParameter("singerid"))
                    """{"status":1,"data":{"total":1,"info":[{"hash":"EEFF33","filename":"Singer A - Artist Song","duration":210}]}}"""
                }
                "/api/v3/special/song" -> {
                    assertEquals("501", request.url.queryParameter("specialid"))
                    assertEquals("1", request.url.queryParameter("page"))
                    assertEquals("20", request.url.queryParameter("pagesize"))
                    """{"status":1,"data":{"total":1,"info":[{"hash":"1122AA","filename":"Singer A - Public Track","duration":190}]}}"""
                }
                else -> error("Unexpected URL: ${request.url}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build()

        val provider = KugouLiteProvider(
            sessionProvider = {
                sessionReads++
                error("Public discovery must not read KugouLite session")
            },
            httpClient = http,
        )

        assertTrue(provider is PagedPlaylistDiscovery)
        assertTrue(provider is PlaylistCatalogCapability)
        assertTrue(provider is RankingCatalogCapability)

        assertEquals(mapOf("轻音乐" to 15L), provider.categories())

        val catPage = provider.discoveryPlaylistPage(15L, 2)
        assertEquals(MusicSource.KugouLite, catPage.items.single().id.sourceId.builtIn)
        assertEquals("${KG_PUBLIC}502", catPage.items.single().id.value)

        val feed = provider.homeFeed(playlistLimit = 10, newSongLimit = 5, rankingLimit = 5)
        assertEquals(MusicSource.KugouLite, feed.recommendedPlaylists.single().id.sourceId.builtIn)
        assertEquals(MusicSource.KugouLite, feed.rankings.single().id.sourceId.builtIn)
        assertEquals(MusicSource.KugouLite, feed.newSongs.single().id.sourceId.builtIn)

        val publicDetail = provider.playlistDetail(feed.recommendedPlaylists.single(), page = 1, pageSize = 20)
        assertEquals(MusicSource.KugouLite, publicDetail.tracks.single().id.sourceId.builtIn)
        assertEquals("1122AA", publicDetail.tracks.single().id.value)

        val rankTracks = provider.rankingTracks(MusicRankingSummary(MusicResourceId(MusicSource.KugouLite, "6666"), "酷狗飙升榜"), 1, 20)
        assertEquals(MusicSource.KugouLite, rankTracks.items.single().id.sourceId.builtIn)

        val albumDetail = provider.albumDetail(MusicAlbumSummary(MusicResourceId(MusicSource.KugouLite, "901"), "Fixture Album"), 1, 20)
        assertEquals("CCDD22", albumDetail.tracks.single().id.value)
        assertEquals(MusicSource.KugouLite, albumDetail.tracks.single().id.sourceId.builtIn)

        val artistDetail = provider.artistDetail(MusicArtistSummary(MusicResourceId(MusicSource.KugouLite, "707"), "Singer A"), 1, 20)
        assertEquals("EEFF33", artistDetail.tracks.single().id.value)
        assertEquals(MusicSource.KugouLite, artistDetail.tracks.single().id.sourceId.builtIn)

        assertEquals(0, sessionReads)
    }

    @Test
    fun kugouLiteRejectsStandardKugouIdsAndIsolatesPrivatePlaylists() = runBlocking {
        var httpCalls = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            httpCalls++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"status":1,"special_db":[]}""".toResponseBody()).build()
        }.build()

        val provider = KugouLiteProvider(
            sessionProvider = { error("Rejected public IDs must not read session") },
            httpClient = http,
        )

        // Standard Kugou resource IDs must not silently cross into KugouLite public catalog.
        val standardPlaylist = MusicPlaylistSummary(MusicResourceId(MusicSource.Kugou, "${KG_PUBLIC}501"), "Standard")
        assertTrue(runCatching { provider.playlistDetail(standardPlaylist, 1, 20) }.exceptionOrNull() is IllegalArgumentException)

        // Private playlists prefixed with KG_PUBLIC must also be rejected by public catalog guard.
        val privateSpoof = MusicPlaylistSummary(
            id = MusicResourceId(MusicSource.KugouLite, "${KG_PUBLIC}501"),
            title = "Private",
            privateLibraryScope = "lite:user",
        )
        assertTrue(runCatching { provider.playlistDetail(privateSpoof, 1, 20) }.exceptionOrNull() is IllegalArgumentException)

        // Empty public special_db page returns empty non-more page cleanly.
        val emptyPage = provider.discoveryPlaylistPage(null, 3)
        assertTrue(emptyPage.items.isEmpty())
        assertFalse(emptyPage.hasMore)
        assertEquals(1, httpCalls)
    }

    @Test
    fun malformedJsonSurfacesAsIoException() = runBlocking {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("not-json".toResponseBody()).build()
        }.build()

        val catalog = LxKugouCatalog(http, MusicSource.KugouLite) { null }
        assertTrue(runCatching { catalog.categories() }.exceptionOrNull() is IOException)
    }
}
