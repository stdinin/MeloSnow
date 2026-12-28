package com.lladlam.melox.core.provider.netease

import com.lladlam.melox.core.music.model.MusicSource
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NeteaseCatalogSearchTest {

    @Test
    fun parsesNeteasePlaylistsAlbumsAndArtistsWithPagination() {
        val playlistJson = JSONObject()
            .put("playlistCount", 45)
            .put("playlists", JSONArray().put(
                JSONObject()
                    .put("id", 9001L)
                    .put("name", "周杰伦全集")
                    .put("coverImgUrl", "http://p1.music.126.net/cover.jpg")
                    .put("trackCount", 120)
                    .put("playCount", 88888L)
                    .put("creator", JSONObject().put("nickname", "音乐策展人")),
            ))
        val playlists = parseNeteasePlaylistSearchPage(playlistJson, page = 1, pageSize = 20)
        assertEquals(1, playlists.items.size)
        assertEquals(MusicSource.Netease, playlists.items.single().id.source)
        assertEquals("9001", playlists.items.single().id.value)
        assertEquals("https://p1.music.126.net/cover.jpg", playlists.items.single().artworkUrl)
        assertEquals("音乐策展人", playlists.items.single().creatorName)
        assertEquals(45L, playlists.total)
        assertTrue(playlists.hasMore)

        val albumJson = JSONObject()
            .put("albumCount", 1)
            .put("albums", JSONArray().put(
                JSONObject()
                    .put("id", 18905L)
                    .put("name", "叶惠美")
                    .put("picUrl", "http://p2.music.126.net/album.jpg")
                    .put("size", 11)
                    .put("artist", JSONObject().put("id", 6452L).put("name", "周杰伦")),
            ))
        val albums = parseNeteaseAlbumSearchPage(albumJson, page = 1, pageSize = 20)
        assertEquals(1, albums.items.size)
        assertEquals("18905", albums.items.single().id.value)
        assertEquals(listOf("周杰伦"), albums.items.single().artists.map { it.name })
        assertEquals(11L, albums.items.single().trackCount)
        assertFalse(albums.hasMore)

        val artistJson = JSONObject()
            .put("artistCount", 25)
            .put("artists", JSONArray().put(
                JSONObject()
                    .put("id", 6452L)
                    .put("name", "周杰伦")
                    .put("img1v1Url", "http://p3.music.126.net/jay.jpg")
                    .put("musicSize", 500)
                    .put("albumSize", 35)
                    .put("alias", JSONArray().put("Jay Chou")),
            ))
        val artists = parseNeteaseArtistSearchPage(artistJson, page = 1, pageSize = 20)
        assertEquals(1, artists.items.size)
        assertEquals("6452", artists.items.single().id.value)
        assertEquals("周杰伦", artists.items.single().name)
        assertEquals("Jay Chou", artists.items.single().description)
        assertTrue(artists.hasMore)
    }

    @Test
    fun neteaseProviderDeclaresCatalogSearchAndPlaylistCapabilities() {
        val provider = NeteaseProvider()
        assertTrue(provider is com.lladlam.melox.core.music.provider.CatalogSearchCapability)
        assertTrue(provider is com.lladlam.melox.core.music.provider.PlaylistCapability)
        assertTrue(provider is com.lladlam.melox.core.music.provider.AlbumCapability)
        assertTrue(provider is com.lladlam.melox.core.music.provider.ArtistCapability)
    }
}
