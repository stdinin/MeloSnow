package com.lladlam.melox.core.network

import com.lladlam.melox.core.music.model.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LxPublicLyricsTest {
    @Test fun kugouFallsBackToLrcWithoutSendingCookies() = kotlinx.coroutines.runBlocking {
        val requests = mutableListOf<okhttp3.Request>()
        val client = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            requests += req
            val body = when (req.url.queryParameter("fmt")) {
                null -> """{"candidates":[{"id":"42","accesskey":"a+b","krctype":1}]}"""
                "krc" -> "{}"
                else -> JSONObject().put("content", java.util.Base64.getEncoder()
                    .encodeToString("[00:01.00]A".toByteArray())).toString()
            }
            okhttp3.Response.Builder().request(req).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val track = MusicTrack(id = MusicResourceId(MusicSource.Kugou, "hash"), title = "A",
            artists = listOf(MusicArtistRef(name = "B")), durationMs = 93000L)
        val doc = LxPublicLyrics(client).kugou(track)
        assertEquals("A", doc.lines.single().text)
        assertEquals("93000", requests.first().url.queryParameter("timelength"))
        assertEquals(listOf(null, "krc", "lrc"), requests.map { it.url.queryParameter("fmt") })
        assertEquals("a+b", requests.last().url.queryParameter("accesskey"))
        assertTrue(requests.all { it.header("Cookie") == null && it.url.isHttps })
    }

    @Test fun kuwoOrdersValidLinesAndGroupsDuplicateTimes() {
        val data = JSONObject("""{"data":{"lrclist":[{"time":"12.50","lineLyric":"B"},
            {"time":"1","lineLyric":"A"},{"time":"1","lineLyric":"A"},
            {"time":"1","lineLyric":"translation"},{"time":-2,"lineLyric":"invalid"}]}}""")
        assertEquals(listOf("A", "B"), kwLyricLines(data).lines.map { it.text })
        assertTrue(kwLyricLines(JSONObject()).lines.isEmpty())
    }
}
