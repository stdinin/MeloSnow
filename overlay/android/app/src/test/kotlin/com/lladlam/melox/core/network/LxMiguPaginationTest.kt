package com.lladlam.melox.core.network

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LxMiguPaginationTest {
    private fun page(total: Long? = null, size: Int = 2) = LxMiguCatalog.parse(
        JSONObject().put("code", "000000").put("songResultData", JSONObject("""
            {"resultList":[[
                {"songId":"1","copyrightId":"A","name":"First"},
                {"songId":"2","copyrightId":"B","name":"Second"}
            ]]}
        """).put("totalCount", total)), 1, size
    )

    @Test fun fullGroupWithoutTotalCanAdvance() {
        assertTrue(page().hasMore)
        assertFalse(page(size = 3).hasMore)
        assertFalse(page(total = 2L).hasMore)
    }

    @Test fun singerIdsArePreservedAndPlaceholderIdsAreIgnored() {
        val root = JSONObject("""{"code":"000000","songResultData":{"resultList":[[
            {"songId":"1","copyrightId":"A","name":"Sample","album":"Release","albumId":"0",
             "singerList":[{"id":"543","name":"First"},{"id":"0","name":"Second"}]},
            {"songId":"0","copyrightId":"B","name":"Invalid"}
        ]]}}""")
        val page = LxMiguCatalog.parse(root, 1, 2)
        val track = page.items.single()
        assertEquals("543", track.artists[0].id?.value)
        assertEquals(LxMiguCatalog.source, track.artists[0].id?.sourceId)
        assertNull(track.artists[1].id)
        assertNull(track.album?.id)
    }

    @Test fun duplicateAndInvalidRecordsDoNotReduceRawPageWidth() {
        val root = JSONObject("""{"code":"000000","songResultData":{"totalCount":0,"resultList":[[
            {"songId":"1","copyrightId":"A","name":"Sample"},
            {"songId":"1","copyrightId":"A","name":"Sample"}
        ]]}}""")
        val page = LxMiguCatalog.parse(root, 2, 2)
        assertEquals(1, page.items.size)
        assertNull(page.total)
        assertTrue(page.hasMore)
    }

    @Test fun malformedResultContainersAreNotSuccessfulEmptyPages() {
        fun parse(data: String) = LxMiguCatalog.parse(
            JSONObject("""{"code":"000000","songResultData":$data}"""), 1, 20
        )
        for (bad in listOf("[]", """{"resultList":{}}""", """{"resultList":"error"}""")) {
            assertThrows(java.io.IOException::class.java) { parse(bad) }
        }
        for (empty in listOf("null", "{}", """{"resultList":null}""", """{"resultList":[]}""")) {
            assertTrue(parse(empty).items.isEmpty())
        }
    }
}
