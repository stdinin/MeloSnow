package com.lladlam.melox.core.provider.kuwo

import com.lladlam.melox.core.music.model.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

/** Audit follow-ups for the public Kuwo catalog: HTML-escaped text and rows without musiclist. */
class KuwoPublicCatalogHardeningTest {
    private fun track(row: JSONObject) = MusicTrack(MusicResourceId(MusicSource.Kuwo, row.getString("MUSICRID")), "T", emptyList())

    @Test fun playlistRowsDecodeHtmlEntitiesAndDropEntityOnlyText() {
        // The first live "轻音乐" search result used to show the upstream "&nbsp;" verbatim.
        val rows = org.json.JSONArray("""[
            {"digest":8,"id":9,"name":"轻音乐&nbsp;纯音乐","uname":"&nbsp;","nickname":"作者&nbsp;A","desc":"&nbsp;","intro":"放松&nbsp;  心情","total":12},
            {"digest":8,"id":10,"name":"&nbsp;","uname":"x"},
            {"digest":8,"id":11,"name":"  A &amp; B &quot;q&quot; &#39;a&#39; &lt;3 &gt; &apos;b&apos; ","uname":"  "}
        ]""")
        val page = kwPlaylistPage(rows, 1, 10, 30L)
        assertEquals(listOf("lx-kw-playlist:9", "lx-kw-playlist:11"), page.items.map { it.id.value })
        assertEquals("轻音乐 纯音乐", page.items[0].title)
        assertEquals("作者 A", page.items[0].creatorName)
        assertEquals("放松 心情", page.items[0].description)
        assertEquals("A & B \"q\" 'a' <3 > 'b'", page.items[1].title)
        assertNull(page.items[1].creatorName)
        assertNull(page.items[1].description)
        assertTrue(page.hasMore)
    }

    @Test fun searchRowsDecodeEntitiesToo() {
        val artist = requireNotNull(kwArtistRow(JSONObject("""{"ARTISTID":"29","NAME":"Simon &amp; Garfunkel&nbsp;"}""")))
        assertEquals("Simon & Garfunkel", artist.name)
        assertEquals("29", artist.id.value)
        assertEquals("R&B 精选", kwAlbumRow(JSONObject("""{"albumid":5,"name":"&nbsp;","album":"R&amp;B 精选&nbsp;"}"""))?.title)
        assertNull(kwAlbumRow(JSONObject("""{"albumid":5,"name":"&nbsp;","album":"&nbsp;"}""")))
        assertNull(kwArtistRow(JSONObject("""{"ARTISTID":"29","NAME":"&nbsp;"}""")))
    }

    @Test fun textDecoderHandlesNamedNumericAndUnknownEntities() {
        assertEquals("R&B; AT&T M&Ms; Q&A &bogus;", kwDecodeText("R&B; AT&T M&Ms; Q&A &bogus;"))
        assertEquals("é中’“x”—·", kwDecodeText("&#233;\u4e2d&#x2019;&#8220;x&#8221;&mdash;&#xB7;"))
        assertEquals("&#x110000; &#xD800;", kwDecodeText("&#x110000; &#xD800;"))
        assertEquals("", kwDecodeText(" \u00a0\u00a0 "))
        assertEquals("a b c", kwDecodeText("\u00a0a\u00a0\u00a0  b   c "))
        assertEquals("&nbsp;", kwDecodeText("&amp;nbsp;"))
        // A numeric ampersand must not trigger a second decode pass either.
        assertEquals("&nbsp; &amp;", kwDecodeText("&#38;nbsp; &#x26;amp;"))
    }

    @Test fun zeroResultWithoutAbslistIsAnEmptyPageWhileTruncationStillFails() {
        // A genuine miss reports TOTAL 0 (often as a string) and omits abslist altogether.
        for (body in listOf("""{"TOTAL":0}""", """{"TOTAL":"0","SHOW":"0"}""", """{"TOTAL":0,"abslist":null}""")) {
            val data = JSONObject(body)
            assertTrue(body, kwSearchRows(data).length() == 0)
            val page = kwResults(data, 1, 30, ::kwArtistRow)
            assertTrue(body, page.items.isEmpty())
            assertEquals(0L, page.total)
            assertFalse(body, page.hasMore)
        }
        // A missing or positive TOTAL without rows is a truncated response, not "no results".
        for (body in listOf("""{}""", """{"TOTAL":"3"}""", """{"TOTAL":12,"abslist":null}""")) {
            assertThrows(org.json.JSONException::class.java) { kwSearchRows(JSONObject(body)) }
        }
    }

    @Test fun missingOrNullMusiclistIsAnEmptyPageNotAnError() {
        for (body in listOf("{}", """{"total":0}""", """{"total":"3","musiclist":null}""", """{"musiclist":[]}""")) {
            val page = kwSongPage(JSONObject(body), 2, 50, ::track)
            assertTrue(body, page.items.isEmpty())
            assertFalse(body, page.hasMore)
        }
        assertTrue(kwTracks(JSONObject("""{"musiclist":null}""")).isEmpty())
        assertTrue(kwTracks(JSONObject("""{"musiclist":"error"}""")).isEmpty())
        // Rows that exist but carry no id are still a format failure.
        assertThrows(IOException::class.java) { kwSongPage(JSONObject("""{"musiclist":[{"name":"no id"}]}"""), 1, 50, ::track) }
        assertEquals(1, kwSongPage(JSONObject("""{"num":"1","musiclist":[{"id":8},{"name":"no id"}]}"""), 1, 50, ::track).items.size)
    }

    @Test fun playlistAndAlbumDetailsStayEmptyWithoutMusiclist() = kotlinx.coroutines.runBlocking {
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            if (url.host == "nplserver.kuwo.cn") assertEquals("MUSIC_9.0.5.0_W1", url.queryParameter("vipver"))
            okhttp3.Response.Builder().request(chain.request()).code(200).message("OK")
                .protocol(okhttp3.Protocol.HTTP_1_1)
                .body("""{"result":"ok","total":"120"}""".toResponseBody()).build()
        }.build()
        val catalog = LxKuwoCatalog(http) { track(it) }
        val detail = catalog.playlist(MusicPlaylistSummary(MusicResourceId(MusicSource.Kuwo, KW_PUBLIC + "42"), "Public"), 3, 50)
        assertTrue(detail.tracks.isEmpty())
        assertEquals(false, detail.hasMore)
        assertEquals(120L, detail.total)
        val album = catalog.album(MusicAlbumSummary(MusicResourceId(MusicSource.Kuwo, "9"), "demo"), 1, 30)
        assertTrue(album.tracks.isEmpty())
        assertEquals(false, album.hasMore)
    }
}
