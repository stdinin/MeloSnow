package com.lladlam.melox.core.network

import com.lladlam.melox.core.provider.kuwo.LxKuwoCatalog
import com.lladlam.melox.core.provider.qqmusic.LxQqCatalog
import com.lladlam.melox.core.provider.qqmusic.qqPublicTransport
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class LxDiscoveryResilienceTest {
    @Test
    fun neteaseArtistDetailWorksAnonymouslyAndSurvivesAlbumsFailure() = runBlocking {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertNull(request.header("Cookie"))
            val path = request.url.encodedPath
            when {
                path.endsWith("/eapi/v1/artist/6452") -> Response.Builder()
                    .request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(
                        """{"code":200,"artist":{"id":6452,"name":"Fixture Artist","briefDesc":"Bio","musicSize":10,"albumSize":2},
                        "hotSongs":[{"id":1001,"name":"Hot Track","ar":[{"name":"Fixture Artist"}],"al":{"id":200,"name":"Album A"},"dt":200000}]}"""
                            .toResponseBody(),
                    ).build()
                path.endsWith("/eapi/artist/head/info/get") -> Response.Builder()
                    .request(request).protocol(Protocol.HTTP_1_1).code(503).message("Unavailable")
                    .body("".toResponseBody()).build()
                path.endsWith("/eapi/artist/albums/6452") -> Response.Builder()
                    .request(request).protocol(Protocol.HTTP_1_1).code(500).message("Server Error")
                    .body("".toResponseBody()).build()
                else -> error("Unexpected NetEase EAPI path: $path")
            }
        }.build()

        val client = NeteaseCollectionDetailsClient(cookieProvider = { "" }, httpClient = http)
        val detail = client.artistDetail(6452L)
        assertEquals("Fixture Artist", detail.name)
        assertEquals(listOf(1001L), detail.hotSongs.map { it.id })
        assertTrue(detail.albums.isEmpty())
        assertNull(detail.followed)
    }

    @Test
    fun qqAndKuwoCatalogsConvertMalformedJsonToIoExceptionAndHandleEmptyTags() = runBlocking {
        val malformedHttp = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("<html>bad gateway</html>".toResponseBody()).build()
        }.build()

        val qqCatalog = LxQqCatalog({ null }, qqPublicTransport(malformedHttp))
        assertTrue(runCatching { qqCatalog.categories() }.exceptionOrNull() is IOException)

        val emptyQq = LxQqCatalog({ null }) {
            JSONObject("""{"code":0,"req_0":{"code":0,"data":{}}}""")
        }
        assertTrue(emptyQq.categories().isEmpty())
        val emptyCat = emptyQq.category(10L, 1, 20)
        assertTrue(emptyCat.items.isEmpty())
        assertFalse(emptyCat.hasMore)

        val kwCatalog = LxKuwoCatalog(malformedHttp) { null }
        assertTrue(runCatching { kwCatalog.tags() }.exceptionOrNull() is IOException)
        assertTrue(runCatching { kwCatalog.byTag(-5L, 1) }.exceptionOrNull() is IOException)

        val emptyKwHttp = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("""{"code":200}""".toResponseBody()).build()
        }.build()
        val emptyKw = LxKuwoCatalog(emptyKwHttp) { null }
        assertTrue(emptyKw.tags().isEmpty())
        val emptyKwTag = emptyKw.byTag(12L, 1)
        assertTrue(emptyKwTag.items.isEmpty())
        assertFalse(emptyKwTag.hasMore)
    }
}
