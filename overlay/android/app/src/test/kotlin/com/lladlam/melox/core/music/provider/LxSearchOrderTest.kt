package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.music.model.*
import org.junit.Assert.assertEquals
import org.junit.Test

class LxSearchOrderTest {
    private fun song(source: MusicSource, name: String, id: String = "1") =
        MusicTrack(MusicResourceId(source, id), name, listOf(MusicArtistRef(name = "示例")))
    private val a = song(MusicSource.Kuwo, "Demo")
    private val b = song(MusicSource.Kugou, "Demo")
    private val live = song(MusicSource.Netease, "Demo (Live)")

    @Test fun ranksBothQueryOrdersAndKeepsIndependentPlatformChoices() {
        for (term in listOf("demo", " DEMO  示例 ", "示例 demo")) {
            assertEquals(listOf(a, b, live), lxSearchOrder(term, listOf(live, a, b, a)))
        }
    }

    @Test fun tiesPreferTheEarlierRankWithinEachProvider() {
        val first = song(MusicSource.Kuwo, "Other")
        val cover = song(MusicSource.Kuwo, "Demo", "2")
        assertEquals(listOf(b, cover, first), lxSearchOrder("Demo", listOf(first, cover, b)))
    }

    @Test fun singleSourcePreservesOriginalRankAndDeduplicatesById() {
        val other = song(MusicSource.Kuwo, "Demo (Live)", "2")
        assertEquals(listOf(other, a), lxSearchOrder("Demo", listOf(other, a, a)))
    }

    @Test fun exactTitleKeepsItsRankWithFullWidthOrNonBreakingSpaces() {
        val exact = song(MusicSource.Kugou, "Demo 示例")
        for (space in listOf("\u3000", "\u00a0", " \u3000\t")) {
            assertEquals(listOf(exact, a), lxSearchOrder("Demo${space}示例", listOf(exact, a)))
            val pasted = exact.copy(title = "Demo${space}示例")
            assertEquals(listOf(pasted, a), lxSearchOrder("Demo 示例", listOf(pasted, a)))
        }
    }
}
