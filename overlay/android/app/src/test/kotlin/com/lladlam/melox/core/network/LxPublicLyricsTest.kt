package com.lladlam.melox.core.network

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LxPublicLyricsTest {
    @Test fun kuwoOrdersValidLinesAndGroupsDuplicateTimes() {
        val data = JSONObject("""{"data":{"lrclist":[{"time":"12.50","lineLyric":"B"},
            {"time":"1","lineLyric":"A"},{"time":"1","lineLyric":"A"},
            {"time":"1","lineLyric":"translation"},{"time":-2,"lineLyric":"invalid"}]}}""")
        assertEquals(listOf("A", "B"), kwLyricLines(data).lines.map { it.text })
        assertTrue(kwLyricLines(JSONObject()).lines.isEmpty())
    }
}
