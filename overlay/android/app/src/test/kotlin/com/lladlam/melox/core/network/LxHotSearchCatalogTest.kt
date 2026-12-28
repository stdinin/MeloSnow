package com.lladlam.melox.core.network

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class LxHotSearchCatalogTest {
    @Test
    fun wyAndTxUseTheirOwnAnonymousChartRequests() = runBlocking {
        val wy = LxWyCatalog { path, args ->
            assertEquals("/api/search/chart/detail", path)
            assertEquals("HOT_SEARCH_SONG#@#", args.getString("id"))
            JSONObject("""{"code":200,"data":{"itemList":[{"searchWord":"Alpha"},{"searchWord":"Alpha"},{"searchWord":null}]}}""")
        }
        assertEquals(listOf("Alpha"), wy.hotSearch())
        val tx = LxHotSearchCatalog(qq = { request ->
            val hot = request.getJSONObject("hotkey")
            assertEquals("GetHotkeyForQQMusicPC", hot.getString("method"))
            assertEquals(0, hot.getJSONObject("param").getInt("uin"))
            assertEquals("", request.getJSONObject("comm").getString("psrf_qqaccess_token"))
            JSONObject("""{"code":0,"hotkey":{"code":0,"data":{"vec_hotkey":[{"query":"Beta"}]}}}""")
        })
        assertEquals(listOf("Beta"), tx.qq())
    }

    @Test
    fun miguKeepsOnlySongTermsAndKuwoSeparatesEmptyFromFailure() = runBlocking {
        var kuwoCalls = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertTrue(request.url.isHttps)
            assertNull(request.header("Authorization"))
            assertNull(request.header("Cookie"))
            val body = when (request.url.host) {
                "jadeite.migu.cn" -> {
                    assertEquals("/music_search/v3/search/hotword", request.url.encodedPath)
                    """{"code":"000000","data":{"hotwords":[{"hotwordList":[
                        {"resourceType":"song","word":"Gamma"},
                        {"resourceType":"singer","word":"Skip"},
                        {"resourceType":"song","word":" Gamma "},
                        {"resourceType":"song","word":null}
                    ]}]}}"""
                }
                "hotword.kuwo.cn" -> {
                    assertEquals("0", request.url.queryParameter("uid"))
                    if (++kuwoCalls == 1) """{"status":"ok","tagvalue":[]}""" else """{"status":"error","tagvalue":[]}"""
                }
                "gateway.kugou.com" -> {
                    assertEquals("/api/v3/search/hot_tab", request.url.encodedPath)
                    assertEquals("msearch.kugou.com", request.header("x-router"))
                    """{"errcode":0,"data":{"list":[{"keywords":[{"keyword":"A &amp; B"}]},
                        {"keywords":[{"keyword":"A & B"},{"keyword":"C"}]}]}}"""
                }
                else -> error(request.url)
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("fixture").body(body.toResponseBody()).build()
        }.build()
        val catalog = LxHotSearchCatalog(http)
        assertEquals(listOf("Gamma"), catalog.migu())
        assertEquals(listOf("A & B", "C"), catalog.kugou())
        assertTrue(catalog.kuwo().isEmpty())
        assertTrue(runCatching { catalog.kuwo() }.exceptionOrNull() is IOException)
    }

    @Test
    fun ttlCacheServesHitsExpiresOnClockAdvanceAndNeverCachesErrorsOrEmpty() = runBlocking {
        var now = 1_000L
        var calls = 0
        val catalog = LxHotSearchCatalog(clock = { now }, cacheTtlMs = 60_000L)

        // Non-empty result is cached within TTL.
        val first = catalog.cached("wy") { calls++; listOf("Song A", "Song B") }
        assertEquals(listOf("Song A", "Song B"), first)
        assertEquals(1, calls)

        now += 30_000L
        val cachedHit = catalog.cached("wy") { calls++; listOf("Should Not Run") }
        assertEquals(listOf("Song A", "Song B"), cachedHit)
        assertEquals(1, calls)

        // Force refresh bypasses warm cache.
        val refreshed = catalog.cached("wy", forceRefresh = true) { calls++; listOf("Song C") }
        assertEquals(listOf("Song C"), refreshed)
        assertEquals(2, calls)

        // Advancing past TTL triggers reload.
        now += 61_000L
        val expired = catalog.cached("wy") { calls++; listOf("Song D") }
        assertEquals(listOf("Song D"), expired)
        assertEquals(3, calls)

        // Empty results and exceptions are never cached.
        var emptyCalls = 0
        assertTrue(catalog.cached("mg") { emptyCalls++; emptyList() }.isEmpty())
        assertEquals(listOf("Recovered"), catalog.cached("mg") { emptyCalls++; listOf("Recovered") })
        assertEquals(2, emptyCalls)

        var failCalls = 0
        assertTrue(runCatching {
            catalog.cached("kw") { failCalls++; throw IOException("timeout") }
        }.exceptionOrNull() is IOException)
        assertEquals(listOf("Kuwo Ok"), catalog.cached("kw") { failCalls++; listOf("Kuwo Ok") })
        assertEquals(2, failCalls)
    }

    @Test
    fun malformedJsonAndMissingFieldsAreHandledSafelyAndKugouLiteMapsToKg() = runBlocking {
        val malformedHttp = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("{broken".toResponseBody()).build()
        }.build()
        val brokenCatalog = LxHotSearchCatalog(malformedHttp)
        assertTrue(runCatching { brokenCatalog.migu() }.exceptionOrNull() is IOException)
        assertTrue(runCatching { brokenCatalog.kugou() }.exceptionOrNull() is IOException)

        val emptyMiguHttp = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("""{"code":"000000","data":{}}""".toResponseBody()).build()
        }.build()
        assertTrue(LxHotSearchCatalog(emptyMiguHttp).migu().isEmpty())

        assertEquals(
            "kg",
            com.lladlam.melox.ui.search.lxHotSearchCacheKey(
                com.lladlam.melox.core.music.model.MusicSource.KugouLite,
                migu = false,
            ),
        )
        assertEquals(
            "mg",
            com.lladlam.melox.ui.search.lxHotSearchCacheKey(null, migu = true),
        )
    }
}
