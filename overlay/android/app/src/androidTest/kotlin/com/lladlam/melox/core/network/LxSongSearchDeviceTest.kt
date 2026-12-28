package com.lladlam.melox.core.network

import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** Real Android JSON and OkHttp execution, with synthetic response bodies and no remote traffic. */
class LxSongSearchDeviceTest {
    @Test fun groupedResultsDoNotEndPaginationEarly() = runBlocking {
        val calls = AtomicInteger()
        val query = "合成 & 测试"
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val page = calls.incrementAndGet()
            // These conditions are surfaced through the callback instead of making a real network request.
            check(request.url.queryParameter("keyword") == query)
            check(request.url.queryParameter("page") == page.toString())
            check(request.header("Cookie") == null)
            val body = when (page) {
                1 -> """{"data":{"lists":[{"FileHash":"A","SongName":"Sample","Grp":[{"FileHash":"B","SongName":"Sample (Live)"}]}]}}"""
                2 -> """{"data":{"lists":[{"FileHash":"C","SongName":"Sample 2"}]}}"""
                3 -> """{"data":{"lists":[]}}"""
                else -> error("Unexpected search page")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val client = LxSongSearch(http, "kg")
        val parse: (JSONObject) -> MusicTrack? = {
            MusicTrack(MusicResourceId(MusicSource.Kugou, it.getString("FileHash")),
                it.getString("SongName"), emptyList())
        }
        val first = client.search(query, 1, 1, parse)
        assertEquals(listOf("A", "B"), first.items.map { it.id.value })
        assertTrue(first.hasMore)
        val second = client.search(query, 2, 1, parse)
        assertEquals(listOf("C"), second.items.map { it.id.value })
        assertTrue(second.hasMore)
        val third = client.search(query, 3, 1, parse)
        assertTrue(third.items.isEmpty())
        assertFalse(third.hasMore)
        val blank = client.search(" ", 1, 1, parse)
        assertTrue(blank.items.isEmpty())
        assertEquals(3, calls.get())
    }
}
