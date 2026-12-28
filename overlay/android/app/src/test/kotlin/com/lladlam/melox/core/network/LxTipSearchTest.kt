package com.lladlam.melox.core.network

import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.SourceId
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class LxTipSearchTest {
    @Test fun buildsAnonymousHttpsRequestsForAllFiveLxPlatforms() {
        val query = "a&b 中文"
        val kw = lxTipSearchRequest("kw", query)
        assertEquals("https", kw.url.scheme)
        assertEquals("tips.kuwo.cn", kw.url.host)
        assertEquals(query, kw.url.queryParameter("w"))
        assertNull(kw.header("Cookie"))

        val kg = lxTipSearchRequest("kg", query)
        assertEquals("https", kg.url.scheme)
        assertEquals("searchtip.kugou.com", kg.url.host)
        assertEquals(query, kg.url.queryParameter("keyword"))
        assertEquals("https://www.kugou.com/", kg.header("Referer"))
        assertNull(kg.header("Cookie"))

        val tx = lxTipSearchRequest("tx", query)
        assertEquals("https", tx.url.scheme)
        assertEquals("c.y.qq.com", tx.url.host)
        assertEquals(query, tx.url.queryParameter("key"))
        assertEquals("https://y.qq.com/portal/player.html", tx.header("Referer"))
        assertNull(tx.header("Cookie"))

        val mg = lxTipSearchRequest("mg", query)
        assertEquals("https", mg.url.scheme)
        assertEquals("music.migu.cn", mg.url.host)
        assertEquals(query, mg.url.queryParameter("keyword"))
        assertEquals("https://music.migu.cn/v3", mg.header("Referer"))
        assertNull(mg.header("Cookie"))

        val wy = lxTipSearchRequest("wy", query)
        assertEquals("POST", wy.method)
        assertEquals("https://music.163.com/weapi/search/suggest/web", wy.url.toString())
        assertEquals("https://music.163.com/", wy.header("Referer"))
        assertEquals("https://music.163.com/", wy.header("Origin"))
        assertNull(wy.header("Cookie"))
        val bodyBuffer = Buffer()
        wy.body!!.writeTo(bodyBuffer)
        val form = bodyBuffer.readUtf8()
        assertTrue(form.contains("params="))
        assertTrue(form.contains("encSecKey="))

        assertThrows(IllegalArgumentException::class.java) { lxTipSearchRequest("other", query) }
    }

    @Test fun parsesAllFivePlatformsWithDecodingAndDedup() {
        assertEquals(
            listOf("Don't Stop", "Say \"Hi\""),
            lxTipSearchItems("kw", "{ 'WORDITEMS': [{'RELWORD': 'Don&#39;t Stop'}, {'RELWORD': 'Don&#x27;t Stop'}, {'RELWORD': 'Say \"Hi\"'}, {'RELWORD': null}] }"),
        )
        assertThrows(IOException::class.java) { lxTipSearchItems("kw", """{"status":"ok"}""") }

        assertEquals(
            listOf("晴天", "晴天 周杰伦"),
            lxTipSearchItems("kg", """{"error_code":0,"data":[{"RecordDatas":[{"HintInfo":"晴天"},{"HintInfo":"晴天 &amp;nbsp;"},{"HintInfo":"晴天 周杰伦"}]}]}""")
                .filterNot { it.contains("nbsp") },
        )
        assertEquals(
            listOf("晴天 & 周杰伦"),
            lxTipSearchItems("kg", """{"errcode":0,"data":[{"RecordDatas":[{"HintInfo":"晴天 &amp; 周杰伦"}]}]}"""),
        )
        assertThrows(IOException::class.java) { lxTipSearchItems("kg", """{"error_code":400}""") }

        assertEquals(
            listOf("晴天 - 周杰伦", "稻香"),
            lxTipSearchItems("tx", """{"code":0,"data":{"song":{"itemlist":[{"name":"晴天","singer":"周杰伦"},{"name":"稻香","singer":null}]}}}"""),
        )
        assertEquals(emptyList<String>(), lxTipSearchItems("tx", """{"code":0,"data":{}}"""))
        assertThrows(IOException::class.java) { lxTipSearchItems("tx", """{"code":1}""") }

        assertEquals(
            listOf("珊瑚海 - 周杰伦、梁心颐", "纯音乐"),
            lxTipSearchItems("wy", """{"code":200,"result":{"songs":[{"name":"珊瑚海","artists":[{"name":"周杰伦"},{"name":"梁心颐"}]},{"name":"纯音乐","artists":[]}]}}"""),
        )
        assertEquals(emptyList<String>(), lxTipSearchItems("wy", """{"code":200,"result":{}}"""))
        assertThrows(IOException::class.java) { lxTipSearchItems("wy", """{"code":400}""") }

        assertEquals(
            listOf("七里香 - 周杰伦", "夜曲"),
            lxTipSearchItems("mg", """{"code":"000000","data":{"songs":[{"name":"七里香","singerName":"周杰伦"},{"name":"夜曲","singerName":null}]}}"""),
        )
        assertEquals(
            listOf("青花瓷 - 周杰伦"),
            lxTipSearchItems("mg", """{"returnCode":"000000","songs":[{"name":"青花瓷","singerName":"周杰伦"}]}"""),
        )
        assertThrows(IOException::class.java) { lxTipSearchItems("mg", """{"code":"999999"}""") }
    }

    @Test fun routesPlatformsUnifiedAndMiguPrefix() {
        val wyId = SourceId.fromBuiltIn(MusicSource.Netease)
        val kwId = SourceId.fromBuiltIn(MusicSource.Kuwo)
        val txId = SourceId.fromBuiltIn(MusicSource.QQMusic)
        val kgId = SourceId.fromBuiltIn(MusicSource.Kugou)

        val mgId = SourceId.MiguPublicSearch
        assertEquals(
            LxTipSearchTarget("mg", "测试", "", true),
            lxTipSearchTarget(MusicSource.Netease, null, MeloXSearchKind.Songs, "测试", true, setOf(mgId)),
        )
        assertEquals(
            LxTipSearchTarget("wy", "测试", "", true),
            lxTipSearchTarget(MusicSource.Netease, null, MeloXSearchKind.Songs, "测试", true, setOf(wyId, mgId)),
        )

        assertEquals(
            LxTipSearchTarget("wy", "晴天", "", true),
            lxTipSearchTarget(MusicSource.Netease, null, MeloXSearchKind.Songs, " 晴天 ", false, emptySet()),
        )
        assertEquals(
            LxTipSearchTarget("tx", "晴天", "", true),
            lxTipSearchTarget(MusicSource.QQMusic, null, MeloXSearchKind.Songs, "晴天", false, emptySet()),
        )
        assertEquals(
            LxTipSearchTarget("kg", "晴天", "", true),
            lxTipSearchTarget(MusicSource.KugouLite, null, MeloXSearchKind.Songs, "晴天", false, emptySet()),
        )
        assertEquals(
            LxTipSearchTarget("kw", "晴天", "", true),
            lxTipSearchTarget(MusicSource.Netease, null, MeloXSearchKind.Songs, "晴天", true, setOf(wyId, kwId, txId)),
        )
        assertEquals(
            LxTipSearchTarget("tx", "晴天", "", true),
            lxTipSearchTarget(MusicSource.QQMusic, null, MeloXSearchKind.Songs, "晴天", true, setOf(wyId, txId, kgId)),
        )
        assertEquals(
            LxTipSearchTarget("wy", "晴天", "", true),
            lxTipSearchTarget(MusicSource.Bilibili, null, MeloXSearchKind.Songs, "晴天", true, setOf(wyId, txId)),
        )
        assertEquals(
            LxTipSearchTarget("mg", "七里香", "咪咕：", false),
            lxTipSearchTarget(MusicSource.Netease, null, MeloXSearchKind.Songs, "咪咕：七里香", false, emptySet()),
        )
        assertNull(lxTipSearchTarget(MusicSource.Netease, null, MeloXSearchKind.Songs, "咪咕：", false, emptySet()))
        assertNull(lxTipSearchTarget(MusicSource.Netease, "plugin:demo", MeloXSearchKind.Songs, "晴天", false, emptySet()))
        assertNull(lxTipSearchTarget(MusicSource.Bilibili, null, MeloXSearchKind.Songs, "晴天", false, emptySet()))
    }

    @Test fun decodesKuwoTipSearchBytesAsUtf8DespiteGb2312Header() = runBlocking {
        val utf8Payload = """{"WORDITEMS":[{"RELWORD":"周杰伦 晴天"}]}""".toByteArray(Charsets.UTF_8)
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(utf8Payload.toResponseBody("text/plain; charset=GB2312".toMediaType()))
                    .build()
            })
            .build()
        val suggestions = LxTipSearch(client).suggest("kw", "周杰伦")
        assertEquals(listOf("周杰伦 晴天"), suggestions)
    }
}
