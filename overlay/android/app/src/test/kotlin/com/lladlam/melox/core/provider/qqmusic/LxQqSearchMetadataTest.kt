package com.lladlam.melox.core.provider.qqmusic

import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.network.LxQqPublicSearchTag
import com.lladlam.melox.core.network.LxSongSearch
import com.lladlam.melox.core.network.RetryInterceptor
import com.lladlam.melox.core.network.lxQqSearchSign
import com.lladlam.melox.core.network.lxSearchRequest
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class LxQqSearchMetadataTest {
    @Test fun signatureMatchesReferenceVectorsAndExactRequestBytes() {
        assertEquals("zzcfa14dde89n1iwax0l5rimr0qwjexceiov4daaee8d6", lxQqSearchSign("hello"))
        assertEquals("zzc90524bbqst0zsadxfxd2ca0wglryjxfa483fb5f7",
            lxQqSearchSign("""{"query":"样例 + &"}"""))
        val request = lxSearchRequest("tx", "样例 + &", 3, 15)
        assertEquals("/cgi-bin/musics.fcg", request.url.encodedPath)
        val body = bodyText(request)
        val payload = JSONObject(body)
        assertEquals(lxQqSearchSign(body), request.url.queryParameter("sign"))
        val comm = payload.getJSONObject("comm")
        assertEquals("19", comm.getString("ct"))
        assertEquals("2151", comm.getString("cv"))
        assertEquals("0", comm.getString("uin"))
        assertEquals("", comm.getString("psrf_qqaccess_token"))
        val param = payload.getJSONObject("music.search.SearchCgiService").getJSONObject("param")
        assertEquals("样例 + &", param.getString("query"))
        assertEquals(3, param.getInt("page_num"))
        assertEquals(15, param.getInt("num_per_page"))
        assertTrue(param.getString("searchid").matches(Regex("[0-9A-F]{32}[0-9]{5}")))
        assertNull(request.header("Cookie"))
        assertNull(request.header("Authorization"))
    }

    @Test fun hostRotationOnlyAppliesToTaggedSignedSearch() {
        val request = lxSearchRequest("tx", "demo", 1, 20)
        assertTrue(RetryInterceptor.isSignedPublicSongSearch(request))
        assertFalse(RetryInterceptor.isSignedPublicSongSearch(
            request.newBuilder().tag(LxQqPublicSearchTag::class.java, null).build()))
        assertFalse(RetryInterceptor.isSignedPublicSongSearch(
            request.newBuilder().url("https://u.y.qq.com/cgi-bin/musics.fcg").build()))
        assertFalse(RetryInterceptor.isSignedPublicSongSearch(
            request.newBuilder().get().build()))
        val hosts = mutableListOf<String>()
        val http = OkHttpClient.Builder().addInterceptor(RetryInterceptor(maxAttempts = 1))
            .addInterceptor { chain ->
                val attempt = chain.request()
                hosts.add(attempt.url.host)
                assertEquals(bodyText(request), bodyText(attempt))
                assertEquals(request.url.queryParameter("sign"), attempt.url.queryParameter("sign"))
                response(attempt, "{}", if (hosts.size == 1) 503 else 200)
            }.build()
        http.newCall(request).execute().use { assertEquals(200, it.code) }
        assertEquals(listOf("u.y.qq.com", "u6.y.qq.com"), hosts)
    }

    @Test fun retriesBusinessErrorsAndMalformedJsonWithNewSearchIds() = runBlocking {
        val ids = mutableListOf<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = bodyText(request)
            assertEquals(lxQqSearchSign(body), request.url.queryParameter("sign"))
            val param = JSONObject(body).getJSONObject("music.search.SearchCgiService").getJSONObject("param")
            ids.add(param.getString("searchid"))
            response(request, when (ids.size) {
                1 -> """{"code":0,"req":{"code":2001}}"""
                2 -> "not-json"
                else -> """{"code":0,"req":{"code":0,"data":{"meta":{"sum":1},"body":{"song":{"list":[{"mid":"SongMid","name":"Demo","singer":[{"name":"Artist","mid":"ArtistMid"}],"album":{"mid":"空"},"file":{"media_mid":"FileMid","size_new":[0,1000]}}]}}}}}"""
            })
        }.build()
        val catalog = QQMusicCatalogClient(sessionProvider = { error("Guest search must not use a session") }, httpClient = http)
        val result = LxSongSearch(http, "tx").search("demo", 1, 30) { catalog.parseTrack(it, assumePlayable = true) }
        val track = result.items.single()
        assertEquals("SongMid", track.id.value)
        assertEquals("https://y.gtimg.cn/music/photo_new/T001R500x500M000ArtistMid.jpg", track.artworkUrl)
        assertNull(track.album)
        assertEquals(AudioQualityTier.Immersive, track.bestQuality)
        assertEquals(3, ids.distinct().size)
        assertFalse(result.hasMore)
    }

    @Test fun emptyPageDoesNotRetryAndHttpErrorsAreNotReplayedHere() {
        var calls = 0
        val empty = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            response(chain.request(), """{"code":0,"req":{"code":0,"data":{"meta":{"sum":0}}}}""")
        }.build()
        runBlocking {
            val page = LxSongSearch(empty, "tx").search("demo", 1, 20) { error("Unexpected row") }
            assertTrue(page.items.isEmpty())
            assertEquals(0L, page.total)
        }
        assertEquals(1, calls)
        val rejected = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            response(chain.request(), "{}", 403)
        }.build()
        assertThrows(IOException::class.java) {
            runBlocking { LxSongSearch(rejected, "tx").search("demo", 1, 20) { error("Unexpected row") } }
        }
        assertEquals(2, calls)
    }

    @Test fun exhaustedBusinessRetriesFailRatherThanReturningFalseEmptyResults() {
        var calls = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            response(chain.request(), """{"req_0":{"code":2001}}""")
        }.build()
        assertThrows(IOException::class.java) {
            runBlocking { LxSongSearch(http, "tx").search("demo", 1, 20) { error("Unexpected row") } }
        }
        assertEquals(3, calls)
    }

    @Test fun numericQualitySlotsKeepPositionsAndDoNotTreatSizesAsBitrates() {
        fun quality(sizes: String) = qqMusicQualityHint(JSONObject("""{"file":{"size_new":$sizes}}"""))
        assertEquals(AudioQualityTier.Master, quality("[250000,0,13000]")?.tier)
        assertNull(quality("[250000]")?.bitrate)
        assertEquals(AudioQualityTier.Immersive, quality("[0,null,120000]")?.tier)
        assertEquals(AudioQualityTier.High, quality("[0,null,0,900]")?.tier)
        assertEquals(320_000, quality("[0,0,0,900]")?.bitrate)
        assertNull(quality("[0,0,0,0,0,900]")) // trial size is not a full-track quality hint
        assertEquals(AudioQualityTier.Lossless, quality("""[{"format":"flac","bitrate":1000}]""")?.tier)
    }

    @Test fun albumArtworkWinsAndMissingAlbumUsesSingerOnlyAsTrackArtwork() {
        val catalog = QQMusicCatalogClient(sessionProvider = { error("Unexpected session") }, httpClient = OkHttpClient())
        val valid = requireNotNull(catalog.parseTrack(JSONObject("""
            {"mid":"A","name":"Demo","album":{"mid":"AlbumMid","name":"Album"},"singer":[{"name":"Singer","mid":"ArtistMid"}]}
        """)))
        assertEquals("AlbumMid", valid.album?.id?.value)
        assertTrue(valid.artworkUrl.orEmpty().contains("T002R300x300M000AlbumMid"))
        val missing = requireNotNull(catalog.parseTrack(JSONObject("""
            {"mid":"A","name":"Demo","album":{"mid":"空","name":"Album"},"singer":[{"name":"Singer","mid":"ArtistMid"}]}
        """)))
        assertNull(missing.album?.id)
        assertNull(missing.album?.artworkUrl)
        assertEquals("https://y.gtimg.cn/music/photo_new/T001R500x500M000ArtistMid.jpg", missing.artworkUrl)
    }

    private fun bodyText(request: Request): String = Buffer().apply { requireNotNull(request.body).writeTo(this) }.readUtf8()

    private fun response(request: Request, payload: String, code: Int = 200): Response =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(code).message("Fixture").body(payload.toResponseBody()).build()
}
