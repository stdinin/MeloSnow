package com.lladlam.melox.core.network

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.io.IOException
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class LxResponseLimitTest {
    private fun client(payload: ByteArray) = OkHttpClient.Builder().addInterceptor { chain ->
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            .code(200).message("OK").body(payload.toResponseBody()).build()
    }.build()

    @Test fun oversizedSuggestionBodyIsRejectedBeforeJsonParsing() {
        val failure = assertThrows(BoundedStreamExceededException::class.java) {
            runBlocking { LxTipSearch(client(ByteArray(1024 * 1024 + 1))).suggest("kg", "fixture") }
        }
        assertEquals(1024 * 1024, failure.limit)
    }

    @Test fun allSongSearchAdaptersRejectOversizedBodies() {
        val payload = ByteArray(8 * 1024 * 1024 + 1)
        for (platform in listOf("kw", "tx", "kg")) {
            val failure = assertThrows(BoundedStreamExceededException::class.java) {
                runBlocking { LxSongSearch(client(payload), platform).search("fixture", 1, 20) { null } }
            }
            assertEquals(8 * 1024 * 1024, failure.limit)
        }
    }
    @Test fun cancellingSearchCancelsTheInFlightTransport() = runBlocking {
        val started = CountDownLatch(1)
        val canceled = CountDownLatch(1)
        val released = CountDownLatch(1)
        val http = OkHttpClient.Builder()
            .eventListener(object : EventListener() {
                override fun canceled(call: Call) { canceled.countDown() }
            })
            .addInterceptor { chain ->
                started.countDown()
                // Never touch the real network. Let the test release a peer that ignored cancellation.
                released.await(3, TimeUnit.SECONDS)
                throw IOException("fixture stopped")
            }.build()
        val job = launch { LxSongSearch(http, "kg").search("fixture", 1, 20) { null } }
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
