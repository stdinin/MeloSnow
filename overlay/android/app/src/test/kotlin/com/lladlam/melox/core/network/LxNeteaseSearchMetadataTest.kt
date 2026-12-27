package com.lladlam.melox.core.network

import com.lladlam.melox.core.music.model.AudioQualityTier
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LxNeteaseSearchMetadataTest {
    private val songClient = NeteaseSearchClient(OkHttpClient())

    @Test fun laterPagesTreatZeroAsUnknownButRespectExplicitEnd() {
        val result = JSONObject("""{"songCount":0,"songs":[{"id":1},{"id":2}]}""")
        val second = songClient.parseLxSongPage(result, 2, 2)
        assertNull(second.total)
        assertTrue(second.hasMore)
        assertFalse(songClient.parseLxSongPage(result, 2, 3).hasMore)
        result.put("hasMore", false)
        assertFalse(songClient.parseLxSongPage(result, 2, 2).hasMore)
        val empty = songClient.parseLxSongPage(JSONObject("""{"songCount":0,"songs":[]}"""), 1, 2)
        assertEquals(0L, empty.total)
        assertFalse(empty.hasMore)
    }

    @Test fun normalizesAlternativeResponseWithoutLosingContinuationOrPrivileges() {
        val catalog = LxWyCatalog { _, _ -> JSONObject("""
          {"data":{"totalCount":null,"hasMore":true,
           "resources":[{"baseInfo":{"simpleSongData":{"id":1}}}],
           "privileges":[{"id":1,"maxbr":320000}]}}
        """) }
        val result = catalog.search("demo", 1, 2, 30)
        assertFalse(result.has("songCount"))
        val page = songClient.parseLxSongPage(result, 2, 30)
        assertTrue(page.hasMore)
        assertEquals(320000, page.items.single().bestBitrate)
    }

    @Test fun songMetadataIgnoresNullAndDeduplicatesWithoutLosingVersions() {
        val page = songClient.parseLxSongPage(JSONObject("""
            {"songCount":4,"songs":[
              {"id":11,"name":"Demo","ar":[{"name":null},{"name":"Singer"}],
               "al":{"name":null,"picUrl":null,"blurPicUrl":"http://example.test/cover"},
               "privilege":{"maxbr":320000}},
              {"id":11,"name":"Duplicate"},
              {"id":12,"name":"Demo","ar":[{"name":"Singer"}]},
              {"id":13,"name":null,"ar":[{"name":null}]}],
             "privileges":[{"id":12,"maxbr":128000}]}
        """), 1, 4)
        assertEquals(listOf(11L, 12L, 13L), page.items.map { it.id })
        val first = page.items[0]
        assertEquals("Singer", first.artists)
        assertEquals("", first.album)
        assertEquals("https://example.test/cover", first.artworkUrl)
        assertEquals(320000, first.bestBitrate)
        assertEquals(AudioQualityTier.High, first.bestQuality)
        assertEquals(128000, page.items[1].bestBitrate)
        assertEquals("未知歌曲", page.items[2].name)
        assertEquals("未知歌手", page.items[2].artists)
    }

    @Test fun catalogSearchMediaIgnoresNullAndKeepsFirstDuplicate() {
        val client = NeteaseUniversalSearchClient({ "" }, OkHttpClient())
        val items = client.parseLxSearchMedia(JSONObject("""
          {"artists":[
           {"id":2,"name":null,"alias":[null,"Alias"],"picUrl":null,"img1v1Url":"http://example.test/avatar"},
           {"id":2,"name":"Duplicate"}]}
        """), MeloXSearchKind.Artists)
        assertEquals(1, items.size)
        assertEquals("未知歌手", items.single().title)
        assertEquals("Alias", items.single().subtitle)
        assertEquals("https://example.test/avatar", items.single().artworkUrl)
    }
}
