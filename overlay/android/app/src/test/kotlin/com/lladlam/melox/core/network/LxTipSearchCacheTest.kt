package com.lladlam.melox.core.network

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class LxTipSearchCacheTest {
    private fun client(requests: AtomicInteger, response: (Int) -> String) =
        OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(response(requests.incrementAndGet()).toResponseBody()).build()
        }.build()

    @Test fun repeatedSuccessfulSuggestionsReuseOnlyMatchingPublicQueryAndPlatform() = runBlocking {
        val requests = AtomicInteger()
        val search = LxTipSearch(client(requests) { """{"WORDITEMS":[{"RELWORD":"Sample"}]}""" })
        assertEquals(listOf("Sample"), search.suggest("kw", " demo "))
        assertEquals(listOf("Sample"), search.suggest("kw", "demo"))
        assertEquals(1, requests.get())
        search.suggest("kw", "another")
        assertEquals(2, requests.get())
    }

    @Test fun cacheExpiresAndIsBounded() = runBlocking {
        val requests = AtomicInteger()
        var now = 0L
        val search = LxTipSearch(client(requests) { """{"WORDITEMS":[{"RELWORD":"Sample"}]}""" }) { now }
        search.suggest("kw", "first")
        now = java.util.concurrent.TimeUnit.SECONDS.toNanos(31)
        search.suggest("kw", "first")
        assertEquals(2, requests.get())
        repeat(64) { search.suggest("kw", "query-$it") }
        search.suggest("kw", "first")
        assertEquals(67, requests.get())
    }

    @Test fun businessErrorIsNeverCached() = runBlocking {
        val requests = AtomicInteger()
        val search = LxTipSearch(client(requests) { if (it == 1) """{"code":503}""" else """{"WORDITEMS":[{"RELWORD":"Sample"}]}""" })
        try {
            search.suggest("kw", "demo")
            fail("Expected IOException")
        } catch (_: java.io.IOException) {}
        assertEquals(listOf("Sample"), search.suggest("kw", "demo"))
        assertEquals(2, requests.get())
    }

    @Test fun emptyResultsAreNeverCached() = runBlocking {
        val requests = AtomicInteger()
        val search = LxTipSearch(client(requests) { if (it == 1) """{"WORDITEMS":[]}""" else """{"WORDITEMS":[{"RELWORD":"Sample"}]}""" })
        assertTrue(search.suggest("kw", "demo").isEmpty())
        assertEquals(listOf("Sample"), search.suggest("kw", "demo"))
        assertEquals(2, requests.get())
    }
}
