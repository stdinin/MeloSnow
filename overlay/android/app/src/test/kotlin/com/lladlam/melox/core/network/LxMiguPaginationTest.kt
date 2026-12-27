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
}
