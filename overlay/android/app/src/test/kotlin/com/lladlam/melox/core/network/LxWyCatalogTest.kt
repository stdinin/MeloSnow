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
                "/api/v1/artist/songs" -> {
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
        assertThrows(IllegalArgumentException::class.java) { c.artistPage(1, 1, 201) }
    }

    @Test fun artistPageRequestsV1ArtistSongsLikeTheLibraryClientAndParsesTotalAndMore() {
        val c = LxWyCatalog { path, args ->
            // /api/v2/artist/songs returned unrelated artists on the live service.
            assertEquals("/api/v1/artist/songs", path)
            assertEquals(6452L, args.getLong("id"))
            assertEquals(40L, args.getLong("offset"))
            assertEquals(20, args.getInt("limit"))
            assertEquals("hot", args.getString("order"))
            // Requested on every page: later pages need total/more to paginate.
            assertTrue(args.getBoolean("total"))
            assertFalse(args.has("cookie"))
            assertFalse(args.has("MUSIC_U"))
            JSONObject("""{"code":200,"songs":[{"id":186016},{"id":186016},{"id":186016}],"total":50,"more":true}""")
        }
        val page = c.artistPage(6452, 3, 20)
        // Raw rows are returned as-is; de-duplication stays with the caller.
        assertEquals(3, page.songs.length())
        assertEquals(186016L, page.songs.getJSONObject(0).getLong("id"))
        assertEquals(50L, page.total)
        assertEquals(true, page.more)
        // The legacy rows-only entry point keeps its JSONArray contract.
        assertEquals(3, c.artist(6452, 3, 20).length())
    }

    @Test fun artistPageTreatsMissingOrNullSongsTotalAndMoreAsUnknown() {
        for (body in listOf("""{"code":200}""", """{"code":200,"songs":null,"total":null,"more":null}""")) {
            val c = LxWyCatalog { _, _ -> JSONObject(body) }
            val page = c.artistPage(6452, 1, 20)
            assertEquals(0, page.songs.length())
            assertNull(page.total)
            assertNull(page.more)
            assertEquals(0, c.artist(6452, 1, 20).length())
        }
        val empty = LxWyCatalog { _, _ -> JSONObject("""{"code":200,"songs":[],"total":0,"more":false}""") }
            .artistPage(6452, 1, 20)
        assertEquals(0, empty.songs.length())
        assertEquals(0L, empty.total)
        assertEquals(false, empty.more)
        // Service failures still surface as IOException instead of an empty page.
        assertThrows(IOException::class.java) { LxWyCatalog { _, _ -> JSONObject("""{"code":800}""") }.artistPage(6452, 1, 20) }
    }

    @Test fun playlistsPageSupportsCategoryPaginationAndGuardsSinglePageCategories() {
        var calls = 0
        val c = LxWyCatalog { path, args ->
            calls++
            when (path) {
                "/api/playlist/list" -> {
                    val offset = args.getLong("offset")
                    assertEquals("华语", args.getString("cat"))
                    if (offset == 0L) {
                        JSONObject("""{"code":200,"total":4,"more":true,"playlists":[{"id":101},{"id":102}]}""")
                    } else {
                        assertEquals(2L, offset)
                        JSONObject("""{"code":200,"total":4,"more":false,"playlists":[{"id":103},{"id":104}]}""")
                    }
                }
                "/api/toplist" -> JSONObject("""{"code":200,"list":[{"id":1}]}""")
                "/api/search/chart/detail" -> JSONObject("""{"code":200,"data":{}}""")
                else -> error(path)
            }
        }
        val page1 = c.playlistsPage("华语", 1, 2)
        assertEquals(2, page1.items.length())
        assertEquals(4L, page1.total)
        assertTrue(page1.hasMore)

        val page2 = c.playlistsPage("华语", 2, 2)
        assertEquals(2, page2.items.length())
        assertFalse(page2.hasMore)

        // Single-page categories never issue redundant network requests on page > 1.
        val chartsP1 = c.playlistsPage("排行榜", 1, 20)
        assertEquals(1, chartsP1.items.length())
        assertFalse(chartsP1.hasMore)
        val callsBeforePage2 = calls
        val chartsP2 = c.playlistsPage("排行榜", 2, 20)
        assertEquals(0, chartsP2.items.length())
        assertFalse(chartsP2.hasMore)
        assertEquals(callsBeforePage2, calls)

        // Missing hotSearch itemList safely returns empty list.
        assertTrue(c.hotSearch().isEmpty())
    }
}
