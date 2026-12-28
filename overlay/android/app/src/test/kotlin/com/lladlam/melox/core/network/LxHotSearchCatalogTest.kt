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
}
