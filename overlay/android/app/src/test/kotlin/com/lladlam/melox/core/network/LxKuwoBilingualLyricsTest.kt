package com.lladlam.melox.core.network

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LxKuwoBilingualLyricsTest {
    @Test fun movesShiftedTranslationsToTheirOriginalLine() {
        val doc = kwLyricLines(JSONObject("""{"data":{"lrclist":[
            {"time":1,"lineLyric":"Original A"},
            {"time":2,"lineLyric":"译句甲"},{"time":2,"lineLyric":"Original B"},
            {"time":3,"lineLyric":"译句乙"},{"time":3,"lineLyric":"Original C"},
            {"time":4,"lineLyric":"译句丙"}
        ]}}"""))
        assertEquals(listOf(1000L, 2000L, 3000L), doc.lines.map { it.timeMs })
        assertEquals(listOf("Original A", "Original B", "Original C"), doc.lines.map { it.text })
        assertEquals(listOf("译句甲", "译句乙", "译句丙"), doc.lines.map { it.translation })
    }

    @Test fun preservesSameTimeTranslationsAndMonolingualLines() {
        val doc = kwLyricLines(JSONObject("""{"data":{"lrclist":[
            {"time":1,"lineLyric":"Original A"},{"time":1,"lineLyric":"译句甲"},
            {"time":2,"lineLyric":"Original B"},{"time":2,"lineLyric":"译句乙"},
            {"time":3,"lineLyric":"Original C"}
        ]}}"""))
        assertEquals(listOf("Original A", "Original B", "Original C"), doc.lines.map { it.text })
        assertEquals("译句甲", doc.lines[0].translation)
        assertEquals("译句乙", doc.lines[1].translation)
        assertTrue(doc.lines[2].translation.isNullOrBlank())
    }
}
