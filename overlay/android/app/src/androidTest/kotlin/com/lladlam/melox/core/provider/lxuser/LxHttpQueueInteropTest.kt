package com.lladlam.melox.core.provider.lxuser

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

/** No network: saturate an isolated executor before the JS request is admitted. */
class LxHttpQueueInteropTest {
    @Test fun fullQueueCallsScriptBackWithErrorAndInitializationCanFinish() {
        val running = CountDownLatch(1)
        val release = CountDownLatch(1)
        LxHttpWorkPool(workers = 1, backlog = 1).use { pool ->
            try {
                assertTrue(pool.submit(Runnable { running.countDown(); release.await(5, TimeUnit.SECONDS) }))
                assertTrue(running.await(3, TimeUnit.SECONDS))
                assertTrue(pool.submit(Runnable {}))
                val client = OkHttpClient.Builder().addInterceptor { error("HTTP must not start") }.build()
                LxUserRuntime(client, 2_000L, pool).use { runtime ->
                    runtime.load(LxUserScript("""
                        lx.request("https://example.invalid/queue", {}, (error, response, body) => {
                          lx.on("request", () => ({ rejected: !!error, empty: response == null && body == null }))
                          lx.send("inited", { sources: { wy: { type: "music", actions: ["musicUrl"], qualitys: ["128k"] } } })
                        })
                    """.trimIndent()))
                    val value = runtime.callAction("musicUrl", mapOf("source" to "wy")) as Map<*, *>
                    assertEquals(true, value["rejected"])
                    assertEquals(true, value["empty"])
                }
            } finally {
                release.countDown()
            }
        }
    }
}
