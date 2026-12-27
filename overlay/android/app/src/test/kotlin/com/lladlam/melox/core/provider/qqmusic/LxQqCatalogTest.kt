package com.lladlam.melox.core.provider.qqmusic

import com.lladlam.melox.core.music.model.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LxQqCatalogTest {
    private val parser = QQMusicCatalogClient({ error("public reads must not consult a session") })
    private fun id(value: String) = MusicResourceId(MusicSource.QQMusic, value)

    private fun catalog(response: String, checkRequest: (JSONObject) -> Unit) =
        LxQqCatalog({ parser.parseTrack(it) }) { payload ->
            assertEquals(0, payload.getJSONObject("comm").getInt("uin"))
            checkRequest(payload.getJSONObject("req_0"))
            JSONObject().put("req_0", JSONObject().put("data", JSONObject(response)))
        }

    @Test fun albumPreservesMidAndTrackOrder() = runBlocking {
        val client = catalog("""{"songList":[{"songInfo":{"mid":"b"}},{"mid":"a"}],"totalNum":5}""") {
            assertEquals("GetAlbumSongList", it.getString("method"))
            val p = it.getJSONObject("param")
            assertEquals("abc", p.getString("albumMid"))
            assertFalse(p.has("albumId"))
            assertEquals(2, p.getInt("begin"))
        }
        val result = client.album(MusicAlbumSummary(id("abc"), "Album"), 2, 2)
        assertEquals(listOf("b", "a"), result.tracks.map { it.id.value })
        assertEquals(true, result.hasMore)
    }

    @Test fun numericAlbumAndEmptyLastPage() = runBlocking {
        val client = catalog("""{"songList":[]}""") {
            assertEquals(42L, it.getJSONObject("param").getLong("albumId"))
        }
        assertEquals(false, client.album(MusicAlbumSummary(id("42"), "Album"), 1, 30).hasMore)
    }

    @Test fun artistSecondPageUsesSingerMidAndNum() = runBlocking {
        val client = catalog("""{"songList":[{"trackInfo":{"mid":"z"}}],"totalNum":31}""") {
            assertEquals("GetSingerSongList", it.getString("method"))
            val p = it.getJSONObject("param")
            assertEquals("xyz", p.getString("singerMid"))
            assertEquals(30, p.getInt("begin"))
            assertEquals(30, p.getInt("num"))
        }
        val result = client.artist(MusicArtistSummary(id("xyz"), "Artist"), 2, 30)
        assertEquals("z", result.tracks.single().id.value)
        assertEquals(false, result.hasMore)
    }
}
