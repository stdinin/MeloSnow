package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.music.model.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LibrarySnapshotTest {
    private fun id(value: String) = MusicResourceId(MusicSource.Netease, value)
    private val track = MusicTrack(id("1001"), "测试曲目", listOf(MusicArtistRef(name = "示例")))
    private val row = MusicPlaylistSummary(id("9001"), "测试歌单", artworkUrl = "https://example.invalid/?secret",
        privateLibraryScope = "private-scope", playlistWriteScope = "private-grant")
    private val key = ImportedPlaylists.key("account-a", row.id)
    private val album = SavedCard(id("2001"), "测试专辑", "https://example.invalid/?secret", "示例")
    private val group = ImportedCollections.key(row.id.sourceId, "account-a", "albums")
    private val snapshot = LibrarySnapshot(listOf(track), listOf(TransferPlaylist(key, row, listOf(track, track))),
        listOf(TransferCollection(group, listOf(album))))

    @Test fun snapshotPreservesScopesByHashAndIntentionalRepeatsButNotCredentials() {
        val bytes = LibraryTransfer.encodeSnapshot(snapshot)
        val text = bytes.decodeToString()
        for (secret in listOf("secret", "account-a", "private-scope", "private-grant")) assertFalse(text.contains(secret))
        val restored = LibraryTransfer.decodeSnapshot(bytes.inputStream())
        assertEquals(listOf(track), restored.favorites)
        assertEquals(key, restored.playlists.single().key)
        assertEquals(row.id, restored.playlists.single().row.id)
        assertEquals(false, restored.playlists.single().row.isEditable)
        assertNull(restored.playlists.single().row.artworkUrl)
        assertNull(restored.playlists.single().row.playlistWriteScope)
        assertEquals(listOf(track, track), restored.playlists.single().tracks)
        assertEquals(group, restored.collections.single().key)
        assertEquals(listOf(album.copy(image = null)), restored.collections.single().rows)
    }

    @Test fun mergePreservesLocalOrderAndMetadataAndOnlyAppendsMissingOccurrences() {
        val second = track.copy(id = id("1002"))
        val changed = track.copy(title = "不同名称")
        val local = listOf(track, second)
        val remote = listOf(second, changed, changed)
        val merged = appendMissingOccurrences(local, remote)
        assertEquals(listOf(track, second, changed), merged)
        assertEquals(merged, appendMissingOccurrences(merged, remote))
    }

    @Test fun rejectsFileTraversalDuplicateKeysWrongSourcesAndIncompleteLists() {
        fun document() = JSONObject(LibraryTransfer.encodeSnapshot(snapshot).decodeToString())
        fun invalid(change: (JSONObject) -> Unit) {
            val data = document()
            change(data)
            assertTrue(runCatching { LibraryTransfer.decodeSnapshot(data.toString().byteInputStream()) }.isFailure)
        }
        invalid { it.getJSONArray("playlists").getJSONObject(0).put("key", "../$key") }
        invalid { it.getJSONArray("collections").getJSONObject(0).put("key", "../$group") }
        invalid { it.getJSONArray("playlists").apply { put(getJSONObject(0)) } }
        invalid { it.getJSONArray("collections").apply { put(getJSONObject(0)) } }
        invalid { it.getJSONArray("playlists").getJSONObject(0).getJSONObject("header").put("count", 3) }
        invalid { it.getJSONArray("playlists").getJSONObject(0).getJSONArray("tracks").getJSONObject(0).put("source", "kuwo") }
        invalid { it.getJSONArray("collections").getJSONObject(0).getJSONArray("rows").apply {
            put(JSONObject(album.copy(id = MusicResourceId(MusicSource.Kuwo, "2002")).encode()))
        } }
    }

    @Test fun invalidSnapshotNeverOpensTheDestinationStream() {
        var opened = false
        val invalid = snapshot.copy(playlists = snapshot.playlists + snapshot.playlists)
        assertTrue(runCatching {
            LibraryTransfer.writeSnapshot(invalid) {
                opened = true
                java.io.ByteArrayOutputStream()
            }
        }.isFailure)
        assertFalse(opened)
    }

    @Test fun acceptsPreviousFavoritesOnlyDocuments() {
        val raw = JSONObject(LibraryTransfer.encodeSnapshot(snapshot).decodeToString())
        raw.put("format", "melosnow-favorites")
        raw.remove("playlists")
        raw.remove("collections")
        assertEquals(LibrarySnapshot(listOf(track)), LibraryTransfer.decodeSnapshot(raw.toString().byteInputStream()))
    }
}
