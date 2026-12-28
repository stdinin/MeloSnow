package com.lladlam.melox.core.provider.netease

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class NeteaseCatalogPaginationTest {
    @Test fun laterZeroTotalIsUnknownAndRawPageWidthIsRetained() {
        val rows = JSONArray().put(JSONObject().put("id", 1)).put(JSONObject().put("id", 1))
        val playlists = parseNeteasePlaylistSearchPage(JSONObject().put("playlistCount", 0).put("playlists", rows), 2, 2)
        val albums = parseNeteaseAlbumSearchPage(JSONObject().put("albumCount", 0).put("albums", rows), 2, 2)
        val artists = parseNeteaseArtistSearchPage(JSONObject().put("artistCount", 0).put("artists", rows), 2, 2)
        for (result in listOf(playlists, albums, artists)) {
            assertNull(result.total)
            assertTrue(result.hasMore)
            assertEquals(1, result.items.size)
        }
    }

    @Test fun skippedRowsDoNotPrematurelyTerminateUnknownTotal() {
        val rows = JSONArray().put(JSONObject().put("id", 10)).put(JSONObject())
        val result = parseNeteaseArtistSearchPage(JSONObject().put("artists", rows), 1, 2)
        assertEquals(1, result.items.size)
        assertTrue(result.hasMore)
    }

    @Test fun emptyPageTerminatesEvenWithStaleTotal() {
        val result = parseNeteaseAlbumSearchPage(JSONObject().put("albumCount", 99).put("hasMore", true).put("albums", JSONArray()), 2, 10)
        assertFalse(result.hasMore)
    }

    @Test fun explicitHasMoreRemainsAuthoritative() {
        val rows = JSONArray().put(JSONObject().put("id", 1))
        val result = parseNeteasePlaylistSearchPage(JSONObject().put("playlistCount", 99).put("hasMore", false).put("playlists", rows), 1, 1)
        assertFalse(result.hasMore)
    }

    @Test(expected = IOException::class)
    fun invalidArrayIsNotASuccessfulEmptyResult() {
        parseNeteasePlaylistSearchPage(JSONObject().put("playlists", JSONObject()), 1, 20)
    }

    @Test fun missingArraysForEmptyResultsAreSupported() {
        assertFalse(parseNeteaseArtistSearchPage(JSONObject().put("artistCount", 0), 1, 20).hasMore)
    }
}
