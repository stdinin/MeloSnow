package com.lladlam.melox.core.provider.lxuser

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

/** Exercises wrapper-android JNI on a device with synthetic script and interceptor-only HTTP. */
class LxNativeRuntimeInteropTest {
    @Test fun waitsForInitedThenUsesReplacementHandlerAndTypedBuffers() {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Thread.sleep(100)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(byteArrayOf(0, 128.toByte(), 255.toByte()).toResponseBody()).build()
        }.build()
        LxUserRuntime(client).use { runtime ->
            runtime.load(LxUserScript("""
                lx.on("request", () => ({ marker: "old" }))
                lx.request("https://example.invalid/fixture", { binary: true }, (error, response, body) => {
                  if (error) throw error
                  const buf = lx.utils.buffer.from("AH+A/w==", "base64")
                  const key = lx.utils.buffer.from("00112233445566778899aabbccddeeff", "hex")
                  const cipher = lx.utils.crypto.aesEncrypt(buf.subarray(1, 3), "aes-128-ecb", key, "")
                  lx.on("request", () => ({
                    marker: "new",
                    body: lx.utils.buffer.bufToString(body, "hex"),
                    responseBody: lx.utils.buffer.bufToString(response.body, "hex"),
                    buffer: lx.utils.buffer.bufToString(buf, "base64"),
                    view: lx.utils.buffer.bufToString(buf.subarray(1, 3), "hex"),
                    cipherLength: cipher.length,
                    randomLength: lx.utils.crypto.randomBytes(4).length,
                  }))
                  lx.send("inited", { sources: { kw: { type: "music", actions: ["lyric"], qualitys: ["128k"] } } })
                })
            """.trimIndent()))
            assertEquals(listOf("inited"), runtime.sentEvents().map { it.first })
            val result = runtime.callAction("lyric", mapOf("source" to "kw")) as Map<*, *>
            assertEquals("new", result["marker"])
            assertEquals("0080ff", result["body"])
            assertEquals("0080ff", result["responseBody"])
            assertEquals("AH+A/w==", result["buffer"])
            assertEquals("7f80", result["view"])
            assertEquals(16, (result["cipherLength"] as Number).toInt())
            assertEquals(4, (result["randomLength"] as Number).toInt())
        }
    }

    @Test fun oversizedResponseReachesScriptAsAnErrorWithoutAResponseBody() {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(object : okhttp3.ResponseBody() {
                    override fun contentLength() = LxMaxHttpResponseBytes + 1
                    override fun contentType(): okhttp3.MediaType? = null
                    override fun source() = okio.Buffer()
                }).build()
        }.build()
        LxUserRuntime(client).use { runtime ->
            runtime.load(LxUserScript("""
                lx.on("request", () => new Promise(resolve => {
                  lx.request("https://example.invalid/too-large", {}, (error, response, body) => {
                    resolve({ error: error instanceof Error, empty: response === null && body === null })
                  })
                }))
                lx.send("inited", {sources: {kw: {type: "music", actions: ["lyric"], qualitys: []}}})
            """.trimIndent()))
            val result = runtime.callAction("lyric", mapOf("source" to "kw")) as Map<*, *>
            assertEquals(true, result["error"])
            assertEquals(true, result["empty"])
        }
    }

    @Test fun stalledInitializationClosesThePartialRuntimeAndAFreshLegacySourceCanLoad() {
        val client = OkHttpClient.Builder().addInterceptor { error("No HTTP expected") }.build()
        LxUserRuntime(client, initializationTimeoutMs = 100).use { runtime ->
            assertThrows(java.util.concurrent.TimeoutException::class.java) {
                runtime.load(LxUserScript("""
                    lx.on("request", () => "https://example.invalid/partial")
                    setTimeout(() => {}, 30_000)
                """.trimIndent()))
            }
            assertThrows(IllegalStateException::class.java) { runtime.supportsSource("kw") }
        }
        LxUserRuntime(client).use { runtime ->
            runtime.load(LxUserScript("module.exports.musicUrl = () => 'https://example.invalid/legacy'"))
            assertEquals("https://example.invalid/legacy", runtime.callAction("musicUrl", mapOf("source" to "kw")))
        }
    }

    @Test fun slowMusicUrlOnlyUsesTheShortDeadlineWhenAnotherCandidateRemains() {
        val fixture = LxUserScript("""
            lx.on("request", () => new Promise(resolve => {
              setTimeout(() => resolve("https://example.invalid/late"), 8_000)
            }))
            lx.send("inited", { sources: { kw: { type: "music", actions: ["musicUrl"], qualitys: ["128k"] } } })
        """.trimIndent())
        val client = OkHttpClient.Builder().addInterceptor { error("No HTTP expected") }.build()
        val args = mapOf("source" to "kw")

        LxUserRuntime(client).use { runtime ->
            runtime.load(fixture)
            assertThrows(java.util.concurrent.TimeoutException::class.java) {
                runtime.callMusicUrl(args, hasNextCandidate = true)
            }
            assertThrows(IllegalStateException::class.java) { runtime.supportsSource("kw") }
        }
        LxUserRuntime(client).use { runtime ->
            runtime.load(fixture)
            assertEquals("https://example.invalid/late", runtime.callMusicUrl(args, hasNextCandidate = false))
        }
    }

    @Test fun abortSuppressesAResponseAlreadyQueuedForTheJsThread() {
        val client = OkHttpClient.Builder().addInterceptor { error("No HTTP expected") }.build()
        LxUserRuntime(client).use { runtime ->
            runtime.load(LxUserScript("""
                lx.on("request", () => new Promise(resolve => {
                  let called = false
                  const abort = lx.request("file:///qa", {}, () => { called = true })
                  abort()
                  setTimeout(() => resolve({ called }), 20)
                }))
                lx.send("inited", { sources: {local: {type: "music", actions: ["lyric"], qualitys: []}} })
            """.trimIndent()))
            val result = runtime.callAction("lyric", mapOf("source" to "local")) as Map<*, *>
            assertEquals(false, result["called"])
        }
    }

    @Test fun evictingAnInstalledSessionStartsASeparateNativeContext() {
        val id = java.util.UUID.randomUUID().toString()
        try {
            val fixture = "module.exports.musicUrl = () => 'https://example.invalid/offline'"
            val first = LxUserRuntime.session(id, fixture)
            assertSame(first, LxUserRuntime.session(id, fixture))
            LxUserRuntime.evict(id)
            assertThrows(IllegalStateException::class.java) { first.supportsSource("kw") }
            val second = LxUserRuntime.session(id, fixture)
            assertNotSame(first, second)
            assertEquals("https://example.invalid/offline", second.callAction("musicUrl", mapOf("source" to "kw")))
        } finally {
            LxUserRuntime.evict(id)
        }
    }

    @Test fun diagnosticReportsMiguWithoutExecutingAPlaybackAction() {
        val client = OkHttpClient.Builder().addInterceptor { error("No HTTP expected") }.build()
        LxUserRuntime(client).use { runtime ->
            val platforms = probeLxPlaybackPlatforms({ true }) {
                runtime.load(LxUserScript("""
                    lx.on("request", () => { throw Error("diagnostics must not invoke playback") })
                    lx.send("inited", { sources: {mg: {type: "music", actions: ["musicUrl"], qualitys: ["128k"]}} })
                """.trimIndent()))
                val supports: (String) -> Boolean = { runtime.supportsSource(it) && runtime.supportsAction(it, "musicUrl") }
                supports
            }
            assertEquals(listOf("mg"), platforms)
        }
    }

    @Test fun workerReceivesPreparedJsonAndBinaryRequestBodies() {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = okio.Buffer().also { checkNotNull(request.body).writeTo(it) }
            val correct = if (request.url.encodedPath == "/json") {
                org.json.JSONObject(body.readUtf8()).getJSONObject("nested").getInt("value") == 17
            } else {
                body.readByteArray().contentEquals(byteArrayOf(0x80.toByte(), 0xff.toByte()))
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("{\"correct\":$correct}".toResponseBody()).build()
        }.build()
        LxUserRuntime(client).use { runtime ->
            runtime.load(LxUserScript("""
                lx.on("request", () => new Promise((resolve, reject) => {
                  lx.request("https://example.invalid/json", {
                    method: "POST", body: { nested: { value: 17 } }
                  }, (error, response, json) => {
                    if (error) return reject(error)
                    lx.request("https://example.invalid/binary", {
                      method: "POST", body: Uint8Array.from([0,128,255,0]).subarray(1,3)
                    }, (error, response, binary) => {
                      if (error) return reject(error)
                      resolve({ json: json.correct, binary: binary.correct })
                    })
                  })
                }))
                lx.send("inited", { sources: {kw: {type:"music", actions:["lyric"], qualitys:[]}} })
            """.trimIndent()))
            val result = runtime.callAction("lyric", mapOf("source" to "kw")) as Map<*, *>
            assertEquals(true, result["json"])
            assertEquals(true, result["binary"])
        }
    }
}
