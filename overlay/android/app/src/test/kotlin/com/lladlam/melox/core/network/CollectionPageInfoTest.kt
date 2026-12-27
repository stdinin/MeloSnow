package com.lladlam.melox.core.network

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CollectionPageInfoTest {
    @Test fun explicitEndAvoidsRequestingAnotherFullPage() {
        val info = CollectionPageInfo(2, 2)
        info.capture(JSONObject().put("count", 4).put("hasMore", false), 2)
        val page = info.checked(listOf("a", "b"))
        assertFalse(page.hasMore)
        assertEquals(4L, page.total)
    }

    @Test fun rejectsSkippedRowsAndPrematureEnd() {
        val info = CollectionPageInfo(1, 2)
        info.capture(JSONObject().put("count", 3), 2)
        assertThrows(IllegalStateException::class.java) { info.checked(listOf("a")) }
        info.capture(JSONObject().put("count", 3).put("hasMore", false), 2)
        assertThrows(IllegalStateException::class.java) { info.checked(listOf("a", "b")) }
        assertThrows(IllegalStateException::class.java) { info.capture(JSONObject(), -1) }
    }
}
