package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.music.model.MusicPage
import org.junit.Assert.*
import org.junit.Test

class DiscoveryPagesTest {
    @Test
    fun keepsFirstOccurrenceInOrderAndStopsARepeatingUnknownPage() {
        val page1 = DiscoveryPages<String>().append(MusicPage(listOf("a", "a", "b"), 1, 3, hasMore = true)) { it }
        val page2 = page1.append(MusicPage(listOf("b", "c"), 2, 3, hasMore = true)) { it }
        val page3 = page2.append(MusicPage(listOf("a", "c"), 3, 3, hasMore = true)) { it }
        assertEquals(listOf("a", "b", "c"), page3.items)
        assertEquals(4, page3.nextPage)
        assertFalse(page3.hasMore)
    }

    @Test
    fun overlapDoesNotEndWhenServerProvidesMoreThanOneFullPage() {
        val page1 = DiscoveryPages<String>().append(MusicPage(listOf("a"), 1, 1, total = 3)) { it }
        val page2 = page1.append(MusicPage(listOf("a"), 2, 1, total = 3)) { it }
        val page3 = page2.append(MusicPage(listOf("b"), 3, 1, total = 3)) { it }
        assertTrue(page2.hasMore)
        assertEquals(listOf("a", "b"), page3.items)
        assertFalse(page3.hasMore)
    }
}
