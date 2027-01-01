package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.music.model.*
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking

class ImportedCollectionsTest {
    private val store = ImportedCollections
    private val row = SavedCard(MusicResourceId(MusicSource.Netease, "78"), "demo", null, "A")
    private val source = row.id.sourceId

    @Test fun localCopiesAreScopedAndPreserveMissingRecords() {
        val key = store.key(source, "one", "albums")
        assertNotEquals(key, store.key(source, "two", "albums"))
        assertNotEquals(key, store.key(source, "one", "artists"))
        assertEquals(row, SavedCard.decode(row.encode()))
        assertEquals(listOf(row), store.merge(listOf(row), emptyList()))
        val changed = row.copy(name = "changed")
        assertEquals(listOf(changed), store.merge(listOf(row), listOf(changed)))
    }

    @Test fun collectionKeysIsolateKugouLiteFromStandardKugou() {
        val lite = SourceId.fromBuiltIn(MusicSource.KugouLite)
        val kugou = SourceId.fromBuiltIn(MusicSource.Kugou)
        for (kind in listOf("albums", "artists")) {
            val liteKey = store.key(lite, "one", kind)
            assertEquals(liteKey, store.key(lite, "one", kind))
            assertTrue(LibraryTransfer.collectionKey(liteKey))
            assertTrue(liteKey.startsWith("$kind-melosnow-import-"))
            // Same owner and kind, but the two Kugou apps never share one local snapshot.
            assertNotEquals(store.key(kugou, "one", kind), liteKey)
            assertTrue(LibraryTransfer.collectionKey(store.key(kugou, "one", kind)))
        }
    }

    @Test fun rejectsLoopsShortReadsAndAccountChanges() {
        assertThrows(IllegalStateException::class.java) {
            runBlocking { store.collect(source, {}) { MusicPage(listOf(row), it, 1, hasMore = true) } }
        }
        assertThrows(IllegalStateException::class.java) {
            runBlocking { store.collect(source, {}) { MusicPage(listOf(row), it, 2, 2) } }
        }
        var current = true
        assertThrows(IllegalStateException::class.java) {
            runBlocking { store.collect(source, { check(current) }) {
                current = false
                MusicPage(listOf(row), it, 2)
            } }
        }
    }

    @Test fun linkedImportsOnlyAcceptCatalogIdsFromTheSelectedPlugin() {
        val plugin = requireNotNull(SourceId.parse("plugin:example.test"))
        val id = MusicResourceId(plugin, "123")
        for (platform in listOf(MusicSource.QQMusic, MusicSource.Kuwo, MusicSource.Kugou, MusicSource.KugouLite)) {
            assertEquals(MusicResourceId(platform, "123"), collectionCatalogId(platform, plugin, id))
        }
        assertThrows(IllegalArgumentException::class.java) { collectionCatalogId(MusicSource.QQMusic, plugin, row.id) }
        val mid = MusicResourceId(plugin, "A012b")
        assertEquals("A012b", collectionCatalogId(MusicSource.QQMusic, plugin, mid).value)
        assertThrows(IllegalArgumentException::class.java) { collectionCatalogId(MusicSource.Kugou, plugin, mid) }
        // KugouLite, like standard Kugou, only admits numeric catalog IDs from the linked plugin.
        assertThrows(IllegalArgumentException::class.java) { collectionCatalogId(MusicSource.KugouLite, plugin, mid) }
        assertThrows(IllegalArgumentException::class.java) { collectionCatalogId(MusicSource.KugouLite, plugin, row.id) }
    }

    @Test fun artistPagesKeepSourceAndStopAtEnd() = runBlocking {
        val next = row.copy(id = MusicResourceId(source, "79"))
        val cards = store.collect(source, {}) { page ->
            MusicPage(listOf(if (page == 1) row else next), page, 1, 2L)
        }
        assertEquals(listOf(row, next), cards)
    }

    @Test fun cancelledFinalPageDoesNotReachAccountChecks() {
        var checks = 0
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            runBlocking {
                store.collect(source, { checks++ }) {
                    coroutineContext[kotlinx.coroutines.Job]!!.cancel()
                    MusicPage(listOf(row), it, 1, 1L)
                }
            }
        }
        assertEquals(1, checks)
    }
    @Test fun rejectsInvalidOrOversizedCollectionTotalsBeforeRequestingAnotherPage() {
        for (invalid in listOf(-1L, LibraryTransfer.maxRows.toLong() + 1L)) {
            var calls = 0
            assertThrows(IllegalStateException::class.java) {
                runBlocking {
                    store.collect(source, {}) { page ->
                        calls++
                        MusicPage(listOf(row), page, 1, total = invalid, hasMore = true)
                    }
                }
            }
            assertEquals(1, calls)
        }
    }

    @Test fun collectionLimitCountsUniqueCardsAcrossPages() = runBlocking {
        val limit = LibraryTransfer.maxRows
        val firstPage = List(limit) { index ->
            row.copy(id = MusicResourceId(source, "album-$index"))
        }
        val accepted = store.collect(source, {}) { page ->
            MusicPage(firstPage, page, limit, total = limit.toLong(), hasMore = false)
        }
        assertEquals(limit, accepted.size)
        var calls = 0
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                store.collect(source, {}) { page ->
                    calls++
                    if (page == 1) MusicPage(firstPage, page, limit, hasMore = true)
                    else MusicPage(listOf(row), page, limit, hasMore = false)
                }
            }
        }
        assertEquals(2, calls)
    }
}
