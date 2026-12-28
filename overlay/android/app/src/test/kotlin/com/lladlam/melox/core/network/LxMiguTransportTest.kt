package com.lladlam.melox.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.Request
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** All requests are intercepted in-process; no live media or platform credentials are used. */
class LxMiguTransportTest {
    @Test fun blankSearchDoesNotCreateRequestAndEncodedQueryUsesPublicMetadataEndpoint() = runBlocking {
        val requests = AtomicInteger()
        val query = "测试 A&B + demo"
        val captured = AtomicReference<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests.incrementAndGet()
            val request = chain.request()
            captured.set(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"code":"000000","songResultData":{"resultList":[]}}""".toResponseBody()).build()
        }.build()
        assertTrue(LxMiguCatalog.search(" ", 1, 20, client).items.isEmpty())
        assertEquals(0, requests.get())
        assertTrue(LxMiguCatalog.search(query, 2, 20, client).items.isEmpty())
        assertEquals(1, requests.get())
        val request = requireNotNull(captured.get())
        assertEquals(query, request.url.queryParameter("text"))
        assertEquals("2", request.url.queryParameter("pageNo"))
        assertEquals("20", request.url.queryParameter("pageSize"))
        assertTrue(request.url.isHttps)
        assertNull(request.header("Cookie"))
        assertNull(request.header("Authorization"))
    }

    @Test fun oversizedBodyIsRejectedBeforeJsonParsing() {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(ByteArray(LX_SONG_RESPONSE_LIMIT + 1).toResponseBody()).build()
        }.build()
        val error = assertThrows(BoundedStreamExceededException::class.java) {
            runBlocking { LxMiguCatalog.search("fixture", 1, 20, client) }
        }
        assertEquals(LX_SONG_RESPONSE_LIMIT, error.limit)
    }

    @Test fun httpErrorIsNotAnEmptyResult() {
        for (code in listOf(429, 503)) {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
                    .body("".toResponseBody()).build()
            }.build()
            val error = assertThrows(IOException::class.java) {
                runBlocking { LxMiguCatalog.search("fixture", 1, 20, client) }
            }
            assertTrue(error.message.orEmpty().contains(code.toString()))
        }
    }

    @Test fun cancellationCancelsInFlightCall() = runBlocking {
        val started = CountDownLatch(1)
        val canceled = CountDownLatch(1)
        val released = CountDownLatch(1)
        val client = OkHttpClient.Builder().eventListener(object : EventListener() {
            override fun canceled(call: Call) { canceled.countDown() }
        }).addInterceptor {
            started.countDown()
            released.await(3, TimeUnit.SECONDS)
            throw IOException("fixture stopped")
        }.build()
        val job = launch { LxMiguCatalog.search("fixture", 1, 20, client) }
        try {
            assertTrue(withContext(Dispatchers.IO) { started.await(3, TimeUnit.SECONDS) })
            job.cancel()
            assertTrue(withContext(Dispatchers.IO) { canceled.await(1, TimeUnit.SECONDS) })
        } finally {
            released.countDown()
            job.cancelAndJoin()
        }
    }
}
