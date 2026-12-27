package com.lladlam.melox.core.network

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class LxSongSearchTest {
    @Test fun pageOriginsAndQueryEncoding() {
        val query = "a&b + 中文"
        val kw = lxSearchRequest("kw", query, 2, 30)
        assertEquals(query, kw.url.queryParameter("all"))
        assertEquals("1", kw.url.queryParameter("pn"))
        val kg = lxSearchRequest("kg", query, 2, 30)
        assertEquals(query, kg.url.queryParameter("keyword"))
        assertEquals("2", kg.url.queryParameter("page"))
        val tx = lxSearchRequest("tx", query, 2, 30)
        assertEquals("POST", tx.method)
        for (item in listOf(kw, kg, tx)) {
            assertTrue(item.url.isHttps)
            assertNull(item.header("Cookie"))
        }
        assertThrows(IllegalArgumentException::class.java) { lxSearchRequest("mg", query, 1, 30) }
    }

    @Test fun decodesGroupedRowsAndChecksErrors() {
        val kw = lxSearchRows("kw", JSONObject("""{"TOTAL":"35","abslist":[{"MUSICRID":"MUSIC_1"}]}"""))
        assertEquals(35L, kw.second)
        val kg = lxSearchRows("kg", JSONObject("""{"data":{"lists":[{"FileHash":"A","Grp":[{"FileHash":"B"}]}]}}"""))
        assertEquals(listOf("A", "B"), kg.first.map { it.getString("FileHash") })
        val tx = lxSearchRows("tx", JSONObject("""{"req":{"data":{"meta":{"sum":1},"body":{"song":{"list":[{"mid":"X"}]}}}}}"""))
        assertEquals("X", tx.first.single().getString("mid"))
        assertThrows(IOException::class.java) { lxSearchRows("kg", JSONObject("""{"error_code":400}""")) }
    }

    @Test fun txGroupedVersionsDoNotInflatePageWidth() {
        val (rows, total, size) = lxSearchRows("tx", JSONObject(
            """{"req_0":{"data":{"body":{"item_song":[{"mid":"a","grp":[{"mid":"b"}]}]}}}}"""
        ))
        assertEquals(listOf("a", "b"), rows.map { it.getString("mid") })
        assertEquals(1, size)
        assertNull(total)
        assertThrows(IOException::class.java) {
            lxSearchRows("tx", JSONObject("""{"req_0":{"code":2001}}"""))
        }
    }
}
