package com.lladlam.melox.core.provider.netease

import com.lladlam.melox.core.music.model.MusicArtistSummary
import com.lladlam.melox.core.music.model.MusicPlaylistSummary
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.network.NeteaseSearchClient
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * Anonymous NetEase collection details through [NeteaseProvider]. Only the EAPI
 * transport is stubbed, so the real request path, encrypted body and parsing run
 * exactly as in production; unexpected traffic fails the test.
 */
class NeteasePublicCollectionDetailTest {
    private val playlistId = MusicResourceId(MusicSource.Netease, "745956260")
    private val artistId = MusicResourceId(MusicSource.Netease, "6452")
    private val playlistSummary = MusicPlaylistSummary(id = playlistId, title = "Fixture")
    private val artistSummary = MusicArtistSummary(id = artistId, name = "周杰伦")

    @Test fun playlistDetailKeepsRepeatedTracksInOriginalOrderAndSlicesAcrossPages() = runBlocking {
        val calls = mutableListOf<String>()
        val provider = provider { request, args ->
            calls += request.url.encodedPath
            assertEquals("/eapi/v3/playlist/detail", request.url.encodedPath)
            assertEquals("https://interface.music.163.com/eapi/v3/playlist/detail", request.url.toString())
            // Anonymous: the guest transport never forwards account credentials.
            assertNull(request.header("Cookie"))
            assertFalse(args.getJSONObject("header").has("MUSIC_U"))
            assertEquals(745956260L, args.getLong("id"))
            assertEquals(1000, args.getInt("n"))
            JSONObject().put("code", 200).put("playlist", JSONObject().put("id", 745956260L)
                .put("tracks", songs(11L, 11L, 22L, 33L, 11L, 44L))).toString()
        }

        val page1 = provider.playlistDetail(playlistSummary, 1, 2)
        assertEquals(listOf("11", "11"), page1.tracks.map { it.id.value })
        assertEquals(6L, page1.total)
        assertEquals(true, page1.hasMore)
        assertTrue(page1.preservesRepeatedTracks)
        assertEquals(listOf("22", "33"), provider.playlistDetail(playlistSummary, 2, 2).tracks.map { it.id.value })
        assertEquals(true, provider.playlistDetail(playlistSummary, 2, 2).hasMore)
        val page3 = provider.playlistDetail(playlistSummary, 3, 2)
        assertEquals(listOf("11", "44"), page3.tracks.map { it.id.value })
        assertEquals(6L, page3.total)
        assertEquals(false, page3.hasMore)
        val beyond = provider.playlistDetail(playlistSummary, 4, 2)
        assertTrue(beyond.tracks.isEmpty())
        assertEquals(false, beyond.hasMore)
        // The whole playlist is read once; later pages only slice the snapshot.
        assertEquals(listOf("/eapi/v3/playlist/detail"), calls)
    }

    @Test fun playlistDetailReturnsAnEmptyPlaylistWhenTracksAreMissingNullOrEmpty() = runBlocking {
        for (playlist in listOf("""{"id":745956260}""", """{"id":745956260,"tracks":null}""", """{"id":745956260,"tracks":[]}""")) {
            val provider = provider { _, _ -> """{"code":200,"playlist":$playlist}""" }
            val detail = provider.playlistDetail(playlistSummary, 1, 20)
            assertTrue(detail.tracks.isEmpty())
            assertEquals(0L, detail.total)
            assertEquals(false, detail.hasMore)
        }
    }

    @Test fun playlistDetailRefusesPrivateOrEditablePlaylistsBeforeAnyRequest() {
        val blocked = listOf(
            playlistSummary.copy(privateLibraryScope = "netease"),
            playlistSummary.copy(privateCollectionId = "netease:playlist:745956260"),
            playlistSummary.copy(playlistWriteScope = "grant"),
            playlistSummary.copy(isEditable = true),
        )
        for (playlist in blocked) {
            val provider = provider { request, _ -> error("private playlist reached the anonymous transport: ${request.url}") }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { provider.playlistDetail(playlist, 1, 20) } }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { provider.playlistDetail(playlist, 2, 20) } }
        }
        // Rows without any account scope remain public even when they declare editability.
        val public = provider { _, _ -> """{"code":200,"playlist":{"id":745956260,"tracks":[]}}""" }
        assertEquals(false, runBlocking { public.playlistDetail(playlistSummary.copy(isEditable = false), 1, 20) }.hasMore)
    }

    @Test fun playlistSnapshotIsOnlyReusedForTheSamePlaylist() = runBlocking {
        val requested = mutableListOf<Long>()
        val provider = provider { _, args ->
            val id = args.getLong("id")
            requested += id
            """{"code":200,"playlist":{"id":$id,"tracks":${songs(if (id == 1L) listOf(101L, 102L) else listOf(201L, 202L))}}}"""
        }
        val first = playlistSummary.copy(id = MusicResourceId(MusicSource.Netease, "1"))
        val second = playlistSummary.copy(id = MusicResourceId(MusicSource.Netease, "2"))
        assertEquals(listOf("101", "102"), provider.playlistDetail(first, 1, 20).tracks.map { it.id.value })
        // Page 2 of the same playlist slices the cached snapshot without another request.
        assertEquals(listOf("102"), provider.playlistDetail(first, 2, 1).tracks.map { it.id.value })
        assertEquals(listOf(1L), requested)
        // Another playlist must never be served rows from the previous snapshot.
        assertEquals(listOf("202"), provider.playlistDetail(second, 2, 1).tracks.map { it.id.value })
        assertEquals(listOf(1L, 2L), requested)
    }

    @Test fun artistDetailTrustsServiceMoreOverPageWidthAndPassesTotalThrough() = runBlocking {
        val offsets = mutableListOf<Long>()
        val provider = provider { request, args ->
            // 周杰伦 (6452): the retired v2 route returned 0/50 of the artist's own songs.
            assertEquals("https://interface.music.163.com/eapi/v1/artist/songs", request.url.toString())
            assertNull(request.header("Cookie"))
            assertFalse(args.getJSONObject("header").has("MUSIC_U"))
            assertEquals(6452L, args.getLong("id"))
            assertEquals("hot", args.getString("order"))
            assertTrue(args.getBoolean("total"))
            assertEquals(20, args.getInt("limit"))
            offsets += args.getLong("offset")
            when (args.getLong("offset")) {
                0L -> page(songs((1..20).map(Int::toLong)), total = 20, more = false) // exact multiple: stop
                40L -> page(songs((41..50).map(Int::toLong)), total = 50, more = true) // short page: continue
                else -> error("unexpected offset ${args.getLong("offset")}")
            }
        }

        val exact = provider.artistDetail(artistSummary, 1, 20)
        assertEquals(20, exact.tracks.size)
        assertEquals(20L, exact.totalTracks)
        assertEquals(false, exact.hasMore)
        val partial = provider.artistDetail(artistSummary, 3, 20)
        assertEquals((41L..50L).map(Long::toString), partial.tracks.map { it.id.value })
        assertEquals(50L, partial.totalTracks)
        assertEquals(true, partial.hasMore)
        assertEquals(listOf(0L, 40L), offsets)
    }

    @Test fun artistDetailFallsBackToTotalThenPageWidthWhenMoreIsAbsent() = runBlocking {
        val byTotal = provider { _, args ->
            when (args.getLong("offset")) {
                0L -> page(songs((1..20).map(Int::toLong)), total = 50)
                20L -> page(songs((21..40).map(Int::toLong)), total = 50)
                40L -> page(songs((41..50).map(Int::toLong)), total = 50)
                else -> error("unexpected offset")
            }
        }
        assertEquals(true, byTotal.artistDetail(artistSummary, 1, 20).hasMore)
        assertEquals(true, byTotal.artistDetail(artistSummary, 2, 20).hasMore)
        val last = byTotal.artistDetail(artistSummary, 3, 20)
        assertEquals(10, last.tracks.size)
        assertEquals(false, last.hasMore)
        assertEquals(50L, last.totalTracks)

        // Without total/more a full page is treated as having more and a short page as the end.
        val blind = provider { _, args ->
            if (args.getLong("offset") == 0L) page(songs((1..20).map(Int::toLong))) else page(songs(1L, 2L, 3L))
        }
        val first = blind.artistDetail(artistSummary, 1, 20)
        assertEquals(true, first.hasMore)
        assertNull(first.totalTracks)
        val end = blind.artistDetail(artistSummary, 2, 20)
        assertEquals(3, end.tracks.size)
        assertEquals(false, end.hasMore)
        assertNull(end.totalTracks)

        // Missing or null songs must not surface as a JSONException.
        val none = provider { _, _ -> """{"code":200,"total":50,"more":false,"songs":null}""" }
            .artistDetail(artistSummary, 1, 20)
        assertTrue(none.tracks.isEmpty())
        assertEquals(false, none.hasMore)
        assertEquals(50L, none.totalTracks)
        val empty = provider { _, _ -> """{"code":200}""" }.artistDetail(artistSummary, 1, 20)
        assertTrue(empty.tracks.isEmpty())
        assertEquals(false, empty.hasMore)
        assertNull(empty.totalTracks)
    }

    @Test fun lxSongsDeduplicatesByDefaultAndKeepsRepeatsOnlyOnRequest() {
        val client = NeteaseSearchClient(OkHttpClient())
        val rows = songs(7L, 7L, 8L, 7L)
        assertEquals(listOf(7L, 8L), client.lxSongs(rows).map { it.id })
        assertEquals(listOf(7L, 8L), client.lxSongs(rows, null).map { it.id })
        assertEquals(listOf(7L, 7L, 8L, 7L), client.lxSongs(rows, deduplicate = false).map { it.id })
    }

    /** Wires [NeteaseProvider] to a stub answering each EAPI request from its decrypted payload. */
    private fun provider(answer: (Request, JSONObject) -> String): NeteaseProvider {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(answer(request, eapiArgs(request)).toResponseBody())
                .build()
        }.build()
        return NeteaseProvider(cookieProvider = { "" }, httpClient = http)
    }

    /** Decrypts the `params` form field of an EAPI request back into its JSON payload. */
    private fun eapiArgs(request: Request): JSONObject {
        val form = Buffer().apply { requireNotNull(request.body).writeTo(this) }.readUtf8()
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec("e82ckenh8dichen8".toByteArray(Charsets.UTF_8), "AES"))
        val plain = String(cipher.doFinal(form.substringAfter("params=").hexToByteArray()), Charsets.UTF_8)
        return JSONObject(plain.substringAfter("-36cd479b6b5-").substringBefore("-36cd479b6b5-"))
    }

    private fun page(songs: JSONArray, total: Int? = null, more: Boolean? = null): String =
        JSONObject().put("code", 200).put("songs", songs).apply {
            total?.let { put("total", it) }
            more?.let { put("more", it) }
        }.toString()

    private fun songs(ids: Collection<Long>): JSONArray = JSONArray().apply {
        ids.forEach { id ->
            put(
                JSONObject().put("id", id).put("name", "Track $id").put("dt", 240_000)
                    .put("ar", JSONArray().put(JSONObject().put("id", 6452L).put("name", "周杰伦")))
                    .put("al", JSONObject().put("id", 50_000L).put("name", "叶惠美")
                        .put("picUrl", "https://p1.music.126.net/cover.jpg")),
            )
        }
    }

    private fun songs(vararg ids: Long): JSONArray = songs(ids.toList())
}
