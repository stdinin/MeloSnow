package com.lladlam.melox.core.network

import kotlinx.coroutines.runBlocking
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
}
