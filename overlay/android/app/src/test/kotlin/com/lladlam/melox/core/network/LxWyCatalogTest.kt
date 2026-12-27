package com.lladlam.melox.core.network

import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LxWyCatalogTest {
    @Test fun normalizesLxRowsAndPreservesLongIds() {
        val catalog = LxWyCatalog { path, args ->
            assertEquals("/api/cloudsearch/pc", path)
            assertEquals("测试", args.getString("s"))
            assertEquals(60L, args.getLong("offset"))
            assertFalse(args.has("cookie"))
            JSONObject("""{"data":{"totalCount":61,"resources":[{},{"baseInfo":{"simpleSongData":{"id":3000000001}}}]}}""")
        }
        val result = catalog.search(" 测试 ", 1, 3, 30)
        assertEquals(61, result.getInt("songCount"))
        assertEquals(3000000001L, result.getJSONArray("songs").getJSONObject(0).getLong("id"))
    }

    @Test fun routesCatalogByKind() {
        for (type in listOf(10, 100, 1000)) {
            val catalog = LxWyCatalog { _, args ->
                assertEquals(type, args.getInt("type"))
                JSONObject("""{"result":{"ok":true}}""")
            }
            assertTrue(catalog.search("demo", type, 1, 20).getBoolean("ok"))
        }
    }

    @Test fun routesDetailsAndLyrics() {
        val c = LxWyCatalog { path, args ->
            when (path) {
                "/api/toplist" -> JSONObject("""{"list":[{"id":1}]}""")
                "/api/playlist/list" -> JSONObject("""{"playlists":[]}""")
                "/api/v3/playlist/detail" -> JSONObject("""{"playlist":{"id":1}}""")
                "/api/v1/album/2" -> JSONObject("""{"songs":[]}""")
                "/api/v2/artist/songs" -> {
                    assertEquals(80, args.getInt("offset"))
                    JSONObject("""{"songs":[]}""")
                }
                "/api/song/lyric/v1" -> JSONObject().put("id", args.getLong("id"))
                else -> error(path)
            }
        }
        assertEquals(1, c.playlists("排行榜", 1, 20).length())
        assertEquals(0, c.playlists("全部", 1, 20).length())
        assertEquals(1L, c.playlist(1).getLong("id"))
        assertEquals(0, c.album(2).length())
        assertEquals(0, c.artist(3, 3, 40).length())
        assertEquals(4L, c.lyric(4).getLong("id"))
    }

    @Test fun rejectsInvalidInputAndMismatchedResources() {
        val c = LxWyCatalog { _, _ -> JSONObject("""{"playlist":{"id":42}}""") }
        assertThrows(IllegalArgumentException::class.java) { c.search("", 1, 1, 20) }
        assertThrows(IllegalArgumentException::class.java) { c.artist(1, 0, 20) }
        assertThrows(IOException::class.java) { c.playlist(7) }
        assertThrows(IOException::class.java) { c.search("test", 1, 1, 20) }
        assertThrows(IOException::class.java) { LxWyCatalog { _, _ -> JSONObject("""{"code":403}""") }.album(2) }
    }
}
