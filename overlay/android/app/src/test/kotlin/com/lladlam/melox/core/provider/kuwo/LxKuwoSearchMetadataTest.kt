package com.lladlam.melox.core.provider.kuwo

import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.network.LxSongSearch
import com.lladlam.melox.core.network.lxSearchRequest
import com.lladlam.melox.core.network.lxSearchRows
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class LxKuwoSearchMetadataTest {
    @Test fun requestMatchesPublicMobileSearchMetadataParameters() {
        val request = lxSearchRequest("kw", "样例 + &", 2, 30)
        assertEquals("样例 + &", request.url.queryParameter("all"))
        assertEquals("1", request.url.queryParameter("pn"))
        assertEquals("30", request.url.queryParameter("rn"))
        assertEquals("1", request.url.queryParameter("show_copyright_off"))
        assertEquals("1", request.url.queryParameter("vipver"))
        assertEquals("kwplayer_ar_9.2.2.1", request.url.queryParameter("ver"))
        assertEquals("794762570", request.url.queryParameter("uid"))
        assertEquals("2012", request.url.queryParameter("strategy"))
        assertNull(request.header("Cookie"))
        assertTrue(request.url.isHttps)
    }

    @Test fun normalizesLegacyQuotesWithoutBreakingStandardJson() {
        val raw = """{'SONGNAME':'样例 "现场"','ARTIST':'A&amp;B','ALBUM':'That\'s \"Demo\"','OTHER':"O'Reilly"}"""
        val json = JSONObject(KuwoJsonNormalizer.normalize(raw))
        assertEquals("样例 \"现场\"", json.getString("SONGNAME"))
        assertEquals("A&amp;B", json.getString("ARTIST"))
        assertEquals("That's \"Demo\"", json.getString("ALBUM"))
        assertEquals("O'Reilly", json.getString("OTHER"))
        val valid = """{"title":"That's \"Demo\""}"""
        assertEquals(valid, KuwoJsonNormalizer.normalize(valid))
    }

    @Test fun songSearchRetriesIncompletePageAndDecodesMislabeledUtf8() = runBlocking {
        var calls = 0
        val http = fixtureClient {
            calls++
            if (calls == 1) "{'TOTAL':'2','SHOW':'0','abslist':[]}" else
                """{'TOTAL':'2','SHOW':'1','abslist':[{'MUSICRID':'MUSIC_42','SONGNAME':'样例 "现场"','ARTIST':'A/B, C&amp;D','ALBUM':'未知专辑','ALBUMID':'0','N_MINFO':'level:s,bitrate:4000,format:flac,size:50M'}]}"""
        }
        val api = KuwoApiClient(http, streamDurationMs = { _, _ -> null })
        val result = LxSongSearch(http, "kw").search("样例", 1, 1, api::parseSearchTrack)
        val song = result.items.single()
        assertEquals("样例 \"现场\"", song.title)
        assertEquals(listOf("A/B, C", "D"), song.artists.map { it.name })
        assertNull(song.album)
        assertEquals(AudioQualityTier.HiResolution, song.bestQuality)
        assertEquals(4_000_000, song.bestBitrate)
        assertEquals(2, calls)
        assertTrue(result.hasMore)
    }

    @Test fun zeroTotalDoesNotRetryOrRequireRows() = runBlocking {
        var calls = 0
        val http = fixtureClient { calls++; """{"TOTAL":"0","SHOW":"0"}""" }
        val result = LxSongSearch(http, "kw").search("unused", 2, 30) { error("Unexpected row") }
        assertTrue(result.items.isEmpty())
        assertEquals(0L, result.total)
        assertFalse(result.hasMore)
        assertEquals(1, calls)
        assertEquals(0, lxSearchRows("kw", JSONObject("""{"TOTAL":"0"}""")).third)
    }

    @Test fun incompleteResultStopsAfterThreeAttempts() {
        var calls = 0
        val http = fixtureClient { calls++; """{"TOTAL":"9","SHOW":"0","abslist":[]}""" }
        assertThrows(IOException::class.java) {
            runBlocking { LxSongSearch(http, "kw").search("unused", 1, 30) { error("Unexpected row") } }
        }
        assertEquals(3, calls)
    }

    @Test fun catalogAlsoDecodesUtf8AndRetriesSearchOnly() = runBlocking {
        var calls = 0
        val http = fixtureClient {
            calls++
            if (calls == 1) """{'TOTAL':'1','SHOW':'0'}""" else
                """{'TOTAL':'1','SHOW':'1','abslist':[{'albumid':'7','name':'专辑 "样例"'}]}"""
        }
        val catalog = LxKuwoCatalog(http) { null }
        val result = kwResults(catalog.search("album", "样例", 1, 30), 1, 30, ::kwAlbumRow)
        assertEquals("专辑 \"样例\"", result.items.single().title)
        assertEquals(2, calls)
        assertFalse(result.hasMore)
    }

    @Test fun otherQualityHintsAndValidAlbumsStayUsable() {
        val api = KuwoApiClient(OkHttpClient(), streamDurationMs = { _, _ -> null })
        val track = requireNotNull(api.parseSearchTrack(JSONObject("""
            {"MUSICRID":"MUSIC_43","SONGNAME":"Demo","ARTIST":"AC/DC, Inc.","ARTISTID":"21",
             "ALBUM":"Demo Album","ALBUMID":"72","N_MINFO":"level:s,bitrate:2000,format:flac,size:20M"}
        """)))
        assertEquals("AC/DC, Inc.", track.artists.single().name)
        assertEquals("21", track.artists.single().id?.value)
        assertEquals("72", track.album?.id?.value)
        assertEquals(AudioQualityTier.Lossless, track.bestQuality)
    }

    private fun fixtureClient(payload: () -> String): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            Response.Builder().request(chain.request()).code(200).message("OK")
                .protocol(Protocol.HTTP_1_1)
                .body(payload().toByteArray(Charsets.UTF_8).toResponseBody("application/json; charset=GB2312".toMediaType()))
                .build()
        }.build()
}
