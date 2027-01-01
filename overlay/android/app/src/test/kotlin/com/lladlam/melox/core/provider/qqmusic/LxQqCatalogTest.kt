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

    @Test fun recommendationsUsePublicIdsAndPreserveRepeatPositions() = runBlocking {
        val feed = catalog("""{"FeedRsp":{"List":[{"Playlist":{"basic":{"tid":123,"title":"Test"}}}]}}""") {
            assertEquals(20, it.getJSONObject("param").getJSONObject("FeedReq").getInt("From"))
        }
        val row = feed.playlists(2, 20).items.single()
        assertEquals(TX_PUBLIC + "123", row.id.value)
        assertEquals(false, row.isEditable)
        val detail = catalog("""{"songlist":[{"mid":"a"},{"mid":"a"}],"total_song_num":4}""") {
            assertEquals(123L, it.getJSONObject("param").getLong("disstid"))
            assertEquals(2, it.getJSONObject("param").getInt("song_begin"))
        }.playlist(row, 2, 2)
        assertEquals(2, detail.tracks.size)
        assertTrue(detail.preservesRepeatedTracks)
        assertEquals(false, detail.hasMore)
    }

    @Test fun publicReaderRejectsAccountListsBeforeAnyRequest() {
        val client = catalog("{}") { fail("must not contact anonymous service") }
        val row = MusicPlaylistSummary(id(TX_PUBLIC + "123"), "Test")
        for (invalid in listOf(row.copy(id = id("123")), row.copy(privateLibraryScope = "scope"),
            row.copy(playlistWriteScope = "grant"), row.copy(privateCollectionId = "private"),
            row.copy(id = id(TX_PUBLIC + "-1")))) {
            assertThrows(IllegalArgumentException::class.java) { runBlocking { client.playlist(invalid, 1, 30) } }
        }
    }

    @Test fun typedSearchKeepsResultsSeparateAndTagsPublicPlaylists() = runBlocking {
        val client = catalog("""{"body":{"songlist":{"list":[{"dissid":"42","dissname":"Public"}]}},"meta":{"sum":1}}""") {
            val params = it.getJSONObject("param")
            assertEquals("中文 + abc", params.getString("query"))
            assertEquals(3, params.getInt("search_type"))
        }
        val row = client.search(" 中文 + abc ", 1, 30, 3, parser::parsePublicPlaylist).items.single()
        assertEquals(TX_PUBLIC + "42", row.id.value)
        assertEquals(false, row.isEditable)
        assertTrue(client.search(" ", 1, 30, 2, parser::parseAlbum).items.isEmpty())
        val artists = catalog("""{"body":{"item_singer":[{"mid":"m","name":"A"}]}}""") {}
        assertEquals("m", artists.search("a", 1, 30, 1, parser::parseArtist).items.single().id.value)
    }

    @Test fun chartPagesRetainServerOrderAndSkipRepeatedGroups() = runBlocking {
        val api = QQMusicApiClient({ error("private session") })
        val client = catalog("""{"group":[{"toplist":[{"topId":4},{"topId":4},{"topId":26}]}]}""") {
            assertEquals("GetAll", it.getString("method"))
        }
        val chart = client.charts(2, 1, api::parseRankings).items.single()
        assertEquals("26", chart.id.value)
        val songs = catalog("""{"songInfoList":[{"mid":"b"},{"mid":"a"}],"data":{"info":{"totalNum":4}}}""") {
            assertEquals(26, it.getJSONObject("param").getInt("topId"))
            assertEquals(2, it.getJSONObject("param").getInt("offset"))
        }.chart(chart, 2, 2)
        assertEquals(listOf("b", "a"), songs.items.map { it.id.value })
        assertFalse(songs.hasMore)
    }

    @Test fun homeOnlyFetchesRequestedSectionsAndLimitsResults() = runBlocking {
        val client = catalog("""{"songlist":[{"mid":"first"},{"mid":"second"}]}""") {
            assertEquals("get_new_song_info", it.getString("method"))
        }
        val home = client.home(0, 1, 0) { _, _ -> error("charts disabled") }
        assertEquals("first", home.newSongs.single().id.value)
        assertTrue(home.recommendedPlaylists.isEmpty())
        assertTrue(home.rankings.isEmpty())
    }

    @Test fun nestedMidKeepsLyricIdAndMediaIdSeparate() {
        val row = JSONObject("""{"mid":{"song":"original"},"id":88,"file":{"media_mid":"media"}}""")
        val track = requireNotNull(parser.parseTrack(row))
        val info = track.providerMetadata as ProviderTrackMetadata.QQMusic
        assertEquals("original", track.id.value)
        assertEquals("original", info.songMid)
        assertEquals("media", info.mediaMid)
        assertEquals(88L, info.numericSongId)
    }

    @Test fun categoryIdsAreServerProvidedAndPagesAreZeroBased() = runBlocking {
        val tags = catalog("""{"v_group":[{"v_item":[{"id":8,"name":"流行"},{"id":9,"name":"排行榜"}]}]}""") {}
        assertEquals(mapOf("流行" to 8L), tags.categories())
        val rows = catalog("""{"content":{"v_item":[{"basic":{"title":"P","tid":900}}],"total_cnt":31}}""") {
            val params = it.getJSONObject("param")
            assertEquals(8L, params.getLong("category_id"))
            assertEquals(1, params.getInt("page"))
        }.category(8L, 2, 30)
        assertEquals(TX_PUBLIC + "900", rows.items.single().id.value)
        assertFalse(rows.hasMore)
    }
    @Test fun recordingCodeSurvivesLocalStorageOnlyWhenValid() {
        val song = requireNotNull(parser.parseTrack(JSONObject("""{"mid":"a","ISRC":"us-abc-22-12345"}""")))
        assertEquals("USABC2212345", song.isrc)
        assertEquals(song.isrc, MeloXTrackJson.decode(MeloXTrackJson.encode(song))?.isrc)
        assertNull(parser.parseTrack(JSONObject("""{"mid":"b","isrc":"invalid"}"""))?.isrc)
    }
    @Test fun duplicatePublicDiscoveryEntriesDoNotChangePageWidthOrFirstMatch() = runBlocking {
        val client = catalog("""{"body":{"item_singer":[{"mid":"m","name":"first"},{"mid":"m","name":"duplicate"}]}}""") {}
        val artists = client.search("a", 1, 2, 1, parser::parseArtist)
        assertEquals(1, artists.items.size)
        assertEquals("m", artists.items.single().id.value)
        assertTrue(artists.hasMore)
        val lists = catalog("""{"FeedRsp":{"List":[{"Playlist":{"basic":{"tid":123,"title":"first"}}},{"Playlist":{"basic":{"tid":123,"title":"duplicate"}}}]}}""") {}
            .playlists(1, 2)
        assertEquals(listOf("first"), lists.items.map { it.title })
        assertTrue(lists.hasMore)
    }
    @Test fun playlistCreatorAcceptsAccountObjectsAndNeverLeaksJsonNull() {
        fun playlist(json: String) = requireNotNull(parser.parsePublicPlaylist(JSONObject(json)))
        // DoSearchForQQMusicDesktop returns creator as an account object, not a string.
        assertEquals("匿名用户", playlist("""{"tid":123,"title":"A","creator":{"name":"匿名用户"}}""").creatorName)
        assertEquals("昵称", playlist("""{"tid":123,"title":"B","creator":{"nickname":"昵称","name":""}}""").creatorName)
        assertEquals("nick", playlist("""{"tid":123,"title":"C","creator":{"nick":"nick"}}""").creatorName)
        assertEquals("直接", playlist("""{"tid":123,"title":"D","creator":{"name":"对象"},"creatorName":"直接"}""").creatorName)
        assertEquals("字符串", playlist("""{"tid":123,"title":"E","creator":"字符串"}""").creatorName)
        val missing = playlist("""{"tid":123,"title":"F","creator":null,"desc":null}""")
        assertEquals(TX_PUBLIC + "123", missing.id.value)
        assertNull(missing.creatorName)
        assertNull(missing.description)
        assertNull(playlist("""{"tid":123,"title":"G","creator":"null"}""").creatorName)
        assertNull(playlist("""{"tid":123,"title":"H","creator":{}}""").creatorName)
        assertNull(playlist("""{"tid":123,"title":"I","creator":{"name":null}}""").creatorName)
        // Any other nested value is dropped instead of rendering as raw JSON.
        assertEquals("QQ音乐歌单", playlist("""{"tid":123,"title":{"name":"x"}}""").title)
        assertNull(playlist("""{"tid":123,"title":"J","desc":["x"]}""").description)
    }
}
