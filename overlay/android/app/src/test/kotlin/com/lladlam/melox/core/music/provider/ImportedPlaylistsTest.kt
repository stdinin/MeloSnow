package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.music.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ImportedPlaylistsTest {
    private fun id(mid: String) = MusicResourceId(MusicSource.QQMusic, mid)
    private val row = MusicPlaylistSummary(id("42"), "List", description = "Example",
        privateLibraryScope = "private-scope", playlistWriteScope = "write-grant")
    private val track = MusicTrack(id("a"), "Track", listOf(MusicArtistRef(name = "A")))

    @Test fun sameListRefreshesInPlaceAndNeverStoresGrants() {
        val key = ImportedPlaylists.key("alice", row.id)
        assertEquals(key, ImportedPlaylists.key("alice", row.id))
        assertNotEquals(key, ImportedPlaylists.key("bob", row.id))
        assertNotEquals(key, ImportedPlaylists.key("alice", MusicResourceId(MusicSource.Kuwo, "42")))
        val meta = ImportedPlaylists.header(row, 1)
        assertFalse(meta.toString().contains("private-scope"))
        assertFalse(meta.toString().contains("write-grant"))
        val stored = ImportedPlaylists.summary(key, meta)
        assertTrue(ImportedPlaylists.owns(stored))
        assertEquals(row.description, stored.description)
        assertEquals(false, stored.isEditable)
    }

    @Test fun onlyLocalSnapshotKeysAreRemovable() {
        val key = ImportedPlaylists.key("alice", row.id)
        assertFalse(ImportedPlaylists.owns(row.copy(id = id(key))))
        for (bad in listOf("../$key", "$key.new", "favorites", key.dropLast(1) + "/")) {
            assertFalse(ImportedPlaylists.owns(row.copy(id = MusicResourceId(MusicSource.Local, bad))))
        }
    }

    @Test fun retainsOrderAndRepeatedTracks() = runBlocking {
        val result = readImportPages(row, { true }) { page ->
            MusicPlaylistDetail(row, if (page == 1) listOf(track, track) else listOf(track.copy(id = id("b"))), 3L)
        }
        assertEquals(listOf("a", "a", "b"), result.map { it.id.value })
    }

    @Test fun rejectsLoopsTruncationAndSessionChanges() {
        assertThrows(IllegalStateException::class.java) {
            runBlocking { readImportPages(row, { true }) { MusicPlaylistDetail(row, listOf(track), 5L) } }
        }
        assertThrows(IllegalStateException::class.java) {
            runBlocking { readImportPages(row, { true }) { MusicPlaylistDetail(row, listOf(track), 5L, false) } }
        }
        var active = true
        assertThrows(IllegalStateException::class.java) {
            runBlocking { readImportPages(row, { active }) { active = false; MusicPlaylistDetail(row, listOf(track), 1L) } }
        }
    }
    @Test fun sameLengthEditsAndReorderingTriggerRefresh() {
        val second = track.copy(id = id("b"))
        val encoded = ImportedPlaylists.header(row, 2).toString() + "\n" +
            ImportedPlaylists.encodeTrack(track) + "\n" + ImportedPlaylists.encodeTrack(second) + "\n"
        fun compare(vararg items: MusicTrack) = ImportedPlaylists.unchanged(encoded.reader().buffered(), row, items.toList())
        assertTrue(compare(track, second))
        assertFalse(compare(second, track))
        assertFalse(compare(track, second.copy(title = "edited")))
        assertFalse(compare(track, track))
        assertFalse(compare(track))
        assertFalse(ImportedPlaylists.encodeTrack(track.copy(persistenceExtras =
            """{"source":"${track.id.sourceId.value}","id":"a","opaque":"secret"}""")).contains("secret"))
    }

    @Test fun missingPageTotalsDoNotExcusePartialImports() {
        val known = row.copy(trackCount = 2)
        assertThrows(IllegalStateException::class.java) {
            runBlocking { readImportPages(known, { true }) { MusicPlaylistDetail(known, listOf(track), null, false) } }
        }
    }
    @Test fun resumeOnlyOffersRowsStillVisibleToTheOriginalAccount() {
        val saved = setOf(ImportedPlaylists.key("a", id("42")), ImportedPlaylists.key("a", id("deleted")))
        val rows = listOf(row, row.copy(id = id("new")), row.copy(id = MusicResourceId(MusicSource.Kuwo, "42")))
        assertEquals(setOf(row.id), ImportedPlaylists.selectPending(rows, "a", saved))
        assertTrue(ImportedPlaylists.selectPending(rows, "b", saved).isEmpty())
        assertTrue(ImportedPlaylists.selectPending(emptyList(), "a", saved).isEmpty())
    }

    @Test fun refreshOnlyMatchesVisibleRowsOnSamePlatformAndAccount() {
        val rows = listOf(row, row.copy(id = id("second")),
            row.copy(id = MusicResourceId(MusicSource.Kugou, row.id.value)))
        val keys = setOf(ImportedPlaylists.key("user", row.id), ImportedPlaylists.key("old", id("second")))
        assertEquals(setOf(row.id), ImportedPlaylists.existingIds("user", rows, keys))
        assertTrue(ImportedPlaylists.existingIds("other", rows, keys).isEmpty())
    }

    @Test fun summaryCountGuidesShortPagesWithoutPaginationMetadata() = runBlocking {
        val known = row.copy(trackCount = 2)
        val songs = readImportPages(known, { true }) { page ->
            check(page <= 2)
            MusicPlaylistDetail(known, listOf(track.copy(id = id(page.toString()))))
        }
        assertEquals(listOf("1", "2"), songs.map { it.id.value })
    }

    @Test fun cancelledFinalPageDoesNotReachAccountChecks() {
        var checks = 0
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            runBlocking {
                readImportPages(row, { checks++; true }) {
                    coroutineContext[kotlinx.coroutines.Job]!!.cancel()
                    MusicPlaylistDetail(row, listOf(track), 1L)
                }
            }
        }
        assertEquals(1, checks)
    }
    @Test fun endlessDistinctPagesAreRejectedAtTheImportLimit() {
        var calls = 0
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                readImportPages(row, { true }) { page ->
                    calls++
                    // Fail promptly on the old implementation, not after exhausting memory.
                    require(page <= 500) { "unexpected unbounded request" }
                    MusicPlaylistDetail(row, listOf(track.copy(id = id(page.toString()))), hasMore = true)
                }
            }
        }
        assertEquals(500, calls)
    }

    @Test fun terminalPageAtLimitIsAcceptedAndNegativeTotalRejected() = runBlocking {
        val result = readImportPages(row, { true }) { page ->
            MusicPlaylistDetail(row, listOf(track.copy(id = id(page.toString()))),
                total = 500L, hasMore = page < 500)
        }
        assertEquals(500, result.size)
        assertThrows(IllegalStateException::class.java) {
            runBlocking { readImportPages(row, { true }) {
                MusicPlaylistDetail(row, emptyList(), total = -1L, hasMore = false)
            } }
        }
        Unit
    }
    @Test fun importAcceptsRowLimitButRejectsOversizedProviderTotalsAndPages() = runBlocking {
        val limit = LibraryTransfer.maxRows
        val accepted = readImportPages(row, { true }) {
            MusicPlaylistDetail(row, List(limit) { track }, total = limit.toLong(), hasMore = false)
        }
        assertEquals(limit, accepted.size)
        var calls = 0
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                readImportPages(row, { true }) {
                    calls++
                    MusicPlaylistDetail(row, listOf(track), total = limit.toLong() + 1, hasMore = true)
                }
            }
        }
        assertEquals(1, calls)
        calls = 0
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                readImportPages(row, { true }) { page ->
                    calls++
                    if (page == 1) MusicPlaylistDetail(row, List(limit) { track }, hasMore = true)
                    else MusicPlaylistDetail(row, listOf(track.copy(id = id("overflow"))), hasMore = false)
                }
            }
        }
        assertEquals(2, calls)
    }
}
