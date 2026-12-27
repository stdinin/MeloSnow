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

    @Test fun artistPagesKeepSourceAndStopAtEnd() = runBlocking {
        val next = row.copy(id = MusicResourceId(source, "79"))
        val cards = store.collect(source, {}) { page ->
            MusicPage(listOf(if (page == 1) row else next), page, 1, 2L)
        }
        assertEquals(listOf(row, next), cards)
    }
}
