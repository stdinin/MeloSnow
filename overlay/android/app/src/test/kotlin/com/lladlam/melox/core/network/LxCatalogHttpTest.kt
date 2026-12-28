package com.lladlam.melox.core.network

import com.lladlam.melox.core.provider.kugou.LxKugouCatalog
import com.lladlam.melox.core.provider.kuwo.LxKuwoCatalog
import com.lladlam.melox.core.provider.qqmusic.LxQqCatalog
import com.lladlam.melox.core.provider.qqmusic.qqPublicTransport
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
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class LxCatalogHttpTest {
    private val readSearch: List<suspend (OkHttpClient) -> Unit> = listOf(
        { client -> LxKugouCatalog(client) { null }.searchPlaylists("fixture", 1, 20) },
        { client -> LxKuwoCatalog(client) { null }.search("album", "fixture", 1, 20) },
        { client -> LxQqCatalog({ null }, qqPublicTransport(client)).search<String>("fixture", 1, 20, 2) { null } },
    )

    @Test fun allPublicDirectorySearchesCancelTheTransport() = runBlocking {
        for (read in readSearch) {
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
            val job = launch { read(client) }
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

    @Test fun allPublicDirectorySearchesRejectOversizedResponseBodies() {
        val bytes = ByteArray(LX_SONG_RESPONSE_LIMIT + 1)
        for (read in readSearch) {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body(bytes.toResponseBody()).build()
            }.build()
            val failure = assertThrows(BoundedStreamExceededException::class.java) {
                runBlocking { read(client) }
            }
            assertEquals(LX_SONG_RESPONSE_LIMIT, failure.limit)
        }
    }
}
