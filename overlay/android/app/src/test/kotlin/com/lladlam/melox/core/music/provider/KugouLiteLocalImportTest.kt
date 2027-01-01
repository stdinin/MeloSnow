package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.music.model.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** KugouLite (酷狗概念版) local import on a plain JVM: no Android context, storage or network. */
class KugouLiteLocalImportTest {
    private val lite = SourceId.fromBuiltIn(MusicSource.KugouLite)
    private fun id(value: String) = MusicResourceId(MusicSource.KugouLite, value)
    private val hash = "A1B2C3D4E5F60718293A4B5C6D7E8F90"
    private val song = MusicTrack(
        id = id("lite-song-1"),
        title = "概念版曲目",
        artists = listOf(MusicArtistRef(id = id("lite-artist-1"), name = "示例歌手")),
        album = MusicAlbumRef(id = id("lite-album-1"), name = "示例专辑", artworkUrl = "https://example.invalid/album.jpg"),
        artworkUrl = "https://example.invalid/cover.jpg",
        durationMs = 269_000L,
        availability = TrackAvailability.Playable,
        providerMetadata = ProviderTrackMetadata.Kugou(hash, 1234567L, "lite-album-audio-1"),
        bestQuality = AudioQualityTier.Lossless,
        bestBitrate = 900_000,
        persistenceExtras = """{"source":"kugou_lite","id":"lite-song-1","opaque":"secret"}""",
        isrc = "TWK970300102",
    )
    private val second = song.copy(id = id("lite-song-2"), title = "概念版曲目二", persistenceExtras = null)
    private val kugouTrack = song.copy(id = MusicResourceId(MusicSource.Kugou, "kugou-song-1"), persistenceExtras = null)

    @Test fun kugouLiteSnapshotKeyHeaderAndTrackMetadataRoundTripAndIsolateFromStandardKugou() {
        // Same account and same original playlist ID still get one snapshot per app.
        val liteKey = ImportedPlaylists.key("lite-user-1", id("735001"))
        val kugouKey = ImportedPlaylists.key("lite-user-1", MusicResourceId(MusicSource.Kugou, "735001"))
        assertEquals(liteKey, ImportedPlaylists.key("lite-user-1", id("735001")))
        assertNotEquals(kugouKey, liteKey)
        assertNotEquals(ImportedPlaylists.key("lite-user-2", id("735001")), liteKey)
        assertTrue(LibraryTransfer.playlistKey(liteKey))

        val original = MusicPlaylistSummary(
            id = id("735001"), title = "概念版歌单", artworkUrl = "https://example.invalid/cover.jpg",
            description = "示例描述", creatorName = "路人甲", trackCount = 1, isEditable = true,
            privateLibraryScope = "private-scope", playlistWriteScope = "write-grant",
        )
        val header = ImportedPlaylists.header(original, 1)
        assertEquals("kugou_lite", header.getString("source"))
        assertEquals("735001", header.getString("id"))
        assertEquals(original.title, header.getString("title"))
        for (secret in listOf("private-scope", "write-grant")) assertFalse(header.toString().contains(secret))

        val stored = ImportedPlaylists.summary(liteKey, header)
        assertTrue(ImportedPlaylists.owns(stored))
        assertEquals(MusicSource.Local, stored.id.source)
        assertEquals("酷狗概念版 · 路人甲", stored.creatorName)
        assertEquals(original.title, stored.title)
        assertEquals(original.description, stored.description)
        assertEquals(original.artworkUrl, stored.artworkUrl)
        assertEquals(1, stored.trackCount)
        assertEquals(false, stored.isEditable)
        assertNull(stored.privateLibraryScope)
        assertNull(stored.playlistWriteScope)
        // The header alone restores the original KugouLite identity, without host-only grants.
        val restoredRow = LibraryTransfer.playlistRow(header)
        assertEquals(original.id, restoredRow.id)
        assertEquals("路人甲", restoredRow.creatorName)
        assertNull(restoredRow.privateLibraryScope)
        assertNull(restoredRow.playlistWriteScope)
        // The standard Kugou list with the same ID is a different snapshot, so it is never "unchanged".
        val snapshot = ImportedPlaylists.header(original, 1).toString() + "\n" + ImportedPlaylists.encodeTrack(song) + "\n"
        assertTrue(ImportedPlaylists.unchanged(snapshot.reader().buffered(), original, listOf(song)))
        assertFalse(ImportedPlaylists.unchanged(snapshot.reader().buffered(),
            original.copy(id = MusicResourceId(MusicSource.Kugou, "735001")), listOf(song)))

        // Track metadata survives the snapshot line format with its KugouLite identity intact.
        val encoded = ImportedPlaylists.encodeTrack(song)
        assertFalse(encoded.contains("secret"))
        val decoded = requireNotNull(MeloXTrackJson.decode(JSONObject(encoded)))
        assertEquals(song.copy(persistenceExtras = null), decoded)
        assertEquals(MusicSource.KugouLite, decoded.id.source)
        assertEquals(lite, decoded.id.sourceId)
        assertEquals(lite, decoded.artists.single().id?.sourceId)
        assertEquals(lite, decoded.album?.id?.sourceId)
        assertEquals(ProviderTrackMetadata.Kugou(hash, 1234567L, "lite-album-audio-1"), decoded.providerMetadata)
        assertNull(decoded.persistenceExtras)
    }

    @Test fun kugouLiteImportPagesPreserveOrderDuplicatesAndAbortOnSessionChange() {
        val third = song.copy(id = id("lite-song-3"), title = "概念版曲目三", persistenceExtras = null)
        val row = MusicPlaylistSummary(id("735001"), "概念版歌单", trackCount = 4)
        var pages = 0
        val tracks = runBlocking {
            readImportPages(row, { true }) { page ->
                pages++
                // Page one repeats a track on purpose: order and duplicates must survive.
                MusicPlaylistDetail(row, if (page == 1) listOf(song, song, second) else listOf(third), 4L, page == 1)
            }
        }
        assertEquals(2, pages)
        assertEquals(listOf(song, song, second, third), tracks)
        assertEquals(listOf("lite-song-1", "lite-song-1", "lite-song-2", "lite-song-3"), tracks.map { it.id.value })
        assertTrue(tracks.all { it.id.sourceId == lite })
        assertEquals(ProviderTrackMetadata.Kugou(hash, 1234567L, "lite-album-audio-1"), tracks.first().providerMetadata)

        // A standard Kugou track inside a KugouLite playlist page is rejected before anything is kept.
        assertThrows(IllegalStateException::class.java) {
            runBlocking { readImportPages(row, { true }) { MusicPlaylistDetail(row, listOf(kugouTrack), 1L, false) } }
        }

        // The account switches after page one was delivered: page two is read but never accepted.
        var current = true
        var loads = 0
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                readImportPages(row, { current }) { page ->
                    loads++
                    if (page == 2) current = false
                    MusicPlaylistDetail(row, listOf(song), 4L, hasMore = true)
                }
            }
        }
        assertEquals(2, loads)
    }

    @Test fun kugouLiteImportedDataSurvivesCrossDeviceLibraryTransferSnapshot() {
        val account = "lite-user-1"
        val playlistKey = ImportedPlaylists.key(account, id("735001"))
        val row = MusicPlaylistSummary(
            id = id("735001"), title = "概念版歌单", artworkUrl = "https://example.invalid/cover.jpg",
            description = "示例描述", creatorName = "路人甲", trackCount = 3, isEditable = true,
            privateLibraryScope = "private-scope", playlistWriteScope = "write-grant",
        )
        val albumKey = ImportedCollections.key(lite, account, "albums")
        val artistKey = ImportedCollections.key(lite, account, "artists")
        val album = SavedCard(id("lite-album-1"), "概念版专辑", "https://example.invalid/album.jpg", "路人甲")
        val artist = SavedCard(id("lite-artist-9"), "概念版歌手", "https://example.invalid/artist.jpg", "示例歌手")
        // Keys stay per app: the same account and IDs on standard Kugou address different files.
        assertNotEquals(playlistKey, ImportedPlaylists.key(account, MusicResourceId(MusicSource.Kugou, "735001")))
        assertNotEquals(albumKey, ImportedCollections.key(SourceId.fromBuiltIn(MusicSource.Kugou), account, "albums"))
        assertTrue(LibraryTransfer.collectionKey(albumKey))
        assertTrue(LibraryTransfer.collectionKey(artistKey))

        // An intentional repeat stays in place; the list keeps its original order.
        val snapshot = LibrarySnapshot(
            favorites = listOf(song, second),
            playlists = listOf(TransferPlaylist(playlistKey, row, listOf(second, song, second))),
            collections = listOf(TransferCollection(albumKey, listOf(album)), TransferCollection(artistKey, listOf(artist))),
        )
        val bytes = LibraryTransfer.encodeSnapshot(snapshot)
        val text = bytes.decodeToString()
        for (secret in listOf("secret", "private-scope", "write-grant", "example.invalid", account)) {
            assertFalse("leaked $secret", text.contains(secret))
        }
        val document = JSONObject(text)
        val header = document.getJSONArray("playlists").getJSONObject(0).getJSONObject("header")
        assertEquals("kugou_lite", header.getString("source"))
        assertEquals("735001", header.getString("id"))

        // Only device-specific or account-bound fields are dropped; identity and provider metadata stay.
        fun clean(track: MusicTrack) = track.copy(
            album = track.album?.copy(artworkUrl = null),
            artworkUrl = null,
            availability = TrackAvailability.Unknown,
            persistenceExtras = null,
        )
        val cleanRow = MusicPlaylistSummary(row.id, row.title, creatorName = "路人甲", description = "示例描述",
            isEditable = false, trackCount = 3)
        val restored = LibraryTransfer.decodeSnapshot(bytes.inputStream())
        assertEquals(listOf(clean(song), clean(second)), restored.favorites)
        assertEquals(MusicSource.KugouLite, restored.favorites.first().id.source)
        assertEquals(ProviderTrackMetadata.Kugou(hash, 1234567L, "lite-album-audio-1"), restored.favorites.first().providerMetadata)
        assertEquals(listOf(TransferPlaylist(playlistKey, cleanRow, listOf(clean(second), clean(song), clean(second)))), restored.playlists)
        assertEquals(listOf(
            TransferCollection(albumKey, listOf(album.copy(image = null))),
            TransferCollection(artistKey, listOf(artist.copy(image = null))),
        ), restored.collections)
        assertEquals(listOf(lite, lite, lite), restored.playlists.single().tracks.map { it.id.sourceId })
        assertEquals(listOf(lite), restored.collections.flatMap { it.rows }.map { it.id.sourceId }.distinct())
        // A restored snapshot re-exports unchanged.
        assertEquals(restored, LibraryTransfer.decodeSnapshot(LibraryTransfer.encodeSnapshot(restored).inputStream()))

        // A KugouLite playlist never carries standard Kugou tracks into a snapshot.
        assertThrows(IllegalArgumentException::class.java) {
            LibraryTransfer.encodeSnapshot(LibrarySnapshot(emptyList(),
                playlists = listOf(TransferPlaylist(playlistKey, row, listOf(kugouTrack)))))
        }
    }

    @Test fun kugouLiteFavoriteTracksForImportRecognizesLikedAndDefaultCollectionNames() = runBlocking {
        val liked = listOf(song, second)
        for (title in listOf("我喜欢", "默认收藏")) {
            val provider = KugouLiteLibraryStub(title, liked)
            val imported = provider.favoriteTracksForImport()
            assertEquals(title, listOf(song.id, second.id), imported.map { it.id })
            assertEquals(title, listOf(MusicSource.KugouLite), imported.map { it.id.source }.distinct())
            assertEquals(title, ProviderTrackMetadata.Kugou(hash, 1234567L, "lite-album-audio-1"), imported.first().providerMetadata)
            // Only the liked collection is opened; no other playlist is guessed by position.
            assertEquals(title, setOf("liked-1"), provider.opened)
        }
        // Without a recognised collection name nothing is read rather than falling back to another list.
        val stranger = KugouLiteLibraryStub("随手建的歌单", liked)
        assertThrows(IllegalStateException::class.java) { runBlocking { stranger.favoriteTracksForImport() } }
        assertEquals(emptySet<String>(), stranger.opened)
        Unit
    }

    private inner class KugouLiteLibraryStub(private val likedTitle: String, private val liked: List<MusicTrack>) :
        MusicProvider, UserLibraryCapability, PlaylistCapability {
        override val source = MusicSource.KugouLite
        override val displayName = "酷狗概念版"
        override val capabilities = setOf(MusicCapability.Library, MusicCapability.Playlists)
        val opened = linkedSetOf<String>()

        override suspend fun accountSummary(): MusicAccountSummary? =
            MusicAccountSummary(MusicSource.KugouLite, "lite-user-1", "概念版用户")

        override suspend fun userPlaylists(page: Int, pageSize: Int): MusicPage<MusicPlaylistSummary> {
            val rows = listOf(
                MusicPlaylistSummary(id("created-1"), "我创建的歌单", trackCount = 5, isEditable = true),
                MusicPlaylistSummary(id("liked-1"), likedTitle, trackCount = liked.size),
                MusicPlaylistSummary(id("subscribed-1"), "收藏的歌单", trackCount = 8),
            )
            return MusicPage(rows, page, pageSize, total = rows.size.toLong())
        }

        override suspend fun playlistDetail(playlist: MusicPlaylistSummary, page: Int, pageSize: Int): MusicPlaylistDetail {
            opened += playlist.id.value
            return MusicPlaylistDetail(playlist, liked, total = liked.size.toLong(), hasMore = false)
        }
    }
}
