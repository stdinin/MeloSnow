package com.lladlam.melox.core.network

import com.lladlam.melox.core.music.model.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LxMiguCatalogTest {
    @Test fun groupedRowsPreserveBothIdentifiers() {
        val result = LxMiguCatalog.parse(JSONObject("""{"code":"000000","songResultData":{"totalCount":3,"resultList":[[
            {"songId":"23","copyrightId":"C1","name":"A","duration":93,"singerList":[{"name":"B"}]},
            {"songId":"24","copyrightId":"C1","name":"A"},{"songId":"25","name":"invalid"}]]}}"""), 1, 2)
        assertTrue(result.hasMore)
        val row = result.items.single()
        assertEquals(93000L, row.durationMs)
        assertEquals("B", row.artistText)
        val restored = requireNotNull(MeloXTrackJson.decode(MeloXTrackJson.encode(row)))
        val info = com.lladlam.melox.core.provider.lxuser.buildLxMusicInfo(restored, "mg", "320k")
        assertEquals("23", info["songmid"])
        assertEquals("C1", info["copyrightId"])
        assertEquals("23" to "C1", LxMiguCatalog.ids(row.id))
        assertNull(LxMiguCatalog.ids(MusicResourceId(MusicSource.Kuwo, row.id.value)))
        assertEquals("abc", LxMiguCatalog.keyword("咪咕： abc"))
        assertNull(LxMiguCatalog.keyword("abc"))
    }
}
