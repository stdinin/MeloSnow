package com.lladlam.melox.core.music.provider

import android.content.Context
import android.content.ContextWrapper
import android.util.AtomicFile
import androidx.test.platform.app.InstrumentationRegistry
import com.lladlam.melox.core.music.model.*
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class LibraryTransferDeviceTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val token = UUID.randomUUID().toString()
    private fun id(suffix: String) = MusicResourceId(MusicSource.Netease, "$token-$suffix")
    private val song = MusicTrack(id("song"), "Fixture", listOf(MusicArtistRef(name = "Test")))

    @Test fun snapshotsMergeIdempotentlyAndKeepAccountCopiesSeparate() {
        val row = MusicPlaylistSummary(id("playlist"), "Local list")
        val listKey = ImportedPlaylists.key(token, row.id)
        val otherKey = ImportedPlaylists.key("$token-other", row.id)
        val albumKey = ImportedCollections.key(row.id.sourceId, token, "albums")
        val otherAlbumKey = ImportedCollections.key(row.id.sourceId, "$token-other", "albums")
        val playlist = TransferPlaylist(listKey, row, listOf(song))
        val album = SavedCard(id("album"), "Local album", null, null)
        val collection = TransferCollection(albumKey, listOf(album))
        try {
            // Simulate an interrupted first write, before the .new file became committed.
            val interruptedPlaylist = File(app.noBackupFilesDir, "imported-playlists/$listKey.new")
            val interruptedCollection = File(app.noBackupFilesDir, "imported-collections/$albumKey.new")
            for (partial in listOf(interruptedPlaylist, interruptedCollection)) {
                partial.parentFile!!.mkdirs()
                partial.writeText("incomplete")
            }
            assertTrue(ImportedPlaylists.restoreTransfer(app, playlist))
            assertFalse(interruptedPlaylist.exists())
            assertThrows(IllegalStateException::class.java) {
                ImportedPlaylists.save(app, token, row, List(LibraryTransfer.maxRows + 1) { song }) {}
            }
            assertFalse(ImportedPlaylists.restoreTransfer(app, playlist))
            val second = song.copy(id = id("second"))
            assertTrue(ImportedPlaylists.restoreTransfer(app, playlist.copy(row = row.copy(title = "Remote"),
                tracks = listOf(second, song, song))))
            val saved = ImportedPlaylists.list(app).single { it.id.value == listKey }
            assertEquals("Local list", saved.title)
            assertEquals(listOf(song, second, song), ImportedPlaylists.tracks(app, saved))
            assertTrue(ImportedPlaylists.restoreTransfer(app, playlist.copy(key = otherKey)))
            assertEquals(1, ImportedCollections.restoreTransfer(app, collection))
            assertFalse(interruptedCollection.exists())
            assertThrows(IllegalStateException::class.java) {
                ImportedCollections.save(app, row.id.sourceId, token, "albums",
                    List(LibraryTransfer.maxRows + 1) { album }) {}
            }
            assertEquals(0, ImportedCollections.restoreTransfer(app, collection.copy(rows = listOf(album.copy(name = "Other")))))
            assertEquals(1, ImportedCollections.restoreTransfer(app, collection.copy(key = otherAlbumKey)))
            assertTrue(listOf(listKey, otherKey).all { key -> ImportedPlaylists.list(app).any { it.id.value == key } })
        } finally {
            listOf(listKey, otherKey).forEach { AtomicFile(File(app.noBackupFilesDir, "imported-playlists/$it")).delete() }
            listOf(albumKey, otherAlbumKey).forEach { AtomicFile(File(app.noBackupFilesDir, "imported-collections/$it")).delete() }
        }
    }

    @Test fun favoriteTransferDoesNotToggleAnExistingDisabledPreference() {
        val context = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int) =
                baseContext.getSharedPreferences("$name-$token", mode)
        }
        try {
            assertEquals(1, MeloXUnifiedFavorites.mergeTransfer(context, listOf(song)))
            assertTrue(MeloXUnifiedFavorites.enabled(context))
            MeloXUnifiedFavorites.setEnabled(context, false)
            assertEquals(0, MeloXUnifiedFavorites.mergeTransfer(context, listOf(song)))
            assertFalse(MeloXUnifiedFavorites.enabled(context))
            assertEquals(listOf(song), MeloXUnifiedFavorites.tracks(context))
        } finally {
            app.deleteSharedPreferences("melox_unified_favorites-$token")
        }
    }
}
