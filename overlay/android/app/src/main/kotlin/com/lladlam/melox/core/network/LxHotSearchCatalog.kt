package com.lladlam.melox.core.network

import com.lladlam.melox.core.provider.qqmusic.qqPublicTransport
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

// LX Mobile c7ea485 and LX Desktop 84b4638, musicSdk/{tx,kw,kg,mg}/hotSearch.js (Apache-2.0).
internal class LxHotSearchCatalog(
    private val http: OkHttpClient = OkHttpClient.Builder().cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false).followSslRedirects(false).callTimeout(8, TimeUnit.SECONDS).build(),
    private val qq: suspend (JSONObject) -> JSONObject = qqPublicTransport(http),
    private val clock: () -> Long = System::currentTimeMillis,
    private val cacheTtlMs: Long = DEFAULT_CACHE_TTL_MS,
) {
    private data class CacheEntry(val words: List<String>, val fetchedAtMs: Long)

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    suspend fun cached(
        key: String,
        forceRefresh: Boolean = false,
        load: suspend () -> List<String>,
    ): List<String> {
        val now = clock()
        if (!forceRefresh && cacheTtlMs > 0L) {
            val hit = cache[key]
            if (hit != null && now - hit.fetchedAtMs < cacheTtlMs) return hit.words
        }
        val fresh = load()
        if (fresh.isNotEmpty() && cacheTtlMs > 0L) {
            cache[key] = CacheEntry(fresh, clock())
        }
        return fresh
    }

    fun clearCache() {
        cache.clear()
    }

    suspend fun qq(): List<String> {
        val comm = JSONObject().put("ct", "19").put("cv", "1803").put("guid", "0").put("patch", "118")
            .put("psrf_access_token_expiresAt", 0).put("psrf_qqaccess_token", "").put("psrf_qqopenid", "")
            .put("psrf_qqunionid", "").put("tmeAppID", "qqmusic").put("tmeLoginType", 0)
            .put("uin", "0").put("wid", "0")
        val hotkey = JSONObject().put("method", "GetHotkeyForQQMusicPC")
            .put("module", "tencent_musicsoso_hotkey.HotkeyService")
            .put("param", JSONObject().put("search_id", "").put("uin", 0))
        val root = qq(JSONObject().put("comm", comm).put("hotkey", hotkey))
        val result = root.optJSONObject("hotkey") ?: throw IOException("QQ 音乐热搜响应缺少 hotkey")
        if (root.optInt("code", -1) != 0 || result.optInt("code", 0) != 0) throw IOException("QQ 音乐热搜请求失败")
        val rows = result.optJSONObject("data")?.optJSONArray("vec_hotkey") ?: return emptyList()
        return hotWords(rows, "query")
    }

    suspend fun kuwo(): List<String> {
        val root = get(
            "https://hotword.kuwo.cn/hotword.s?prod=kwplayer_ar_9.3.0.1&corp=kuwo&newver=2&vipver=9.3.0.1&source=kwplayer_ar_9.3.0.1_40.apk&p2p=1&notrace=0&uid=0&plat=kwplayer_ar&rformat=json&encoding=utf8&tabid=1",
            "Dalvik/2.1.0 (Linux; U; Android 9;)",
        )
        if (root.optString("status") != "ok") throw IOException("酷我热搜请求失败")
        val rows = root.optJSONArray("tagvalue") ?: return emptyList()
        return hotWords(rows, "key")
    }

    suspend fun migu(): List<String> {
        val root = get("https://jadeite.migu.cn/music_search/v3/search/hotword")
        if (root.optString("code") != "000000") throw IOException("咪咕热搜请求失败")
        val groups = root.optJSONObject("data")?.optJSONArray("hotwords") ?: return emptyList()
        if (groups.length() == 0) return emptyList()
        val rows = groups.optJSONObject(0)?.optJSONArray("hotwordList") ?: return emptyList()
        return hotWords(rows, "word", "song")
    }

    suspend fun kugou(): List<String> {
        // Fixed anonymous request fields published by LX. They are not read from a user session.
        val request = Request.Builder()
            .url("https://gateway.kugou.com/api/v3/search/hot_tab?signature=ee44edb9d7155821412d220bcaf509dd&appid=1005&clientver=10026&plat=0")
            .header("dfid", "1ssiv93oVqMp27cirf2CvoF1")
            .header("mid", "156798703528610303473757548878786007104")
            .header("clienttime", "1584257267")
            .header("x-router", "msearch.kugou.com")
            .header("User-Agent", "Android9-AndroidPhone-10020-130-0-searchrecommendprotocol-wifi")
            .header("kg-rc", "1").build()
        val root = read(request)
        if (root.optInt("errcode", -1) != 0) throw IOException("酷狗热搜请求失败")
        val groups = root.optJSONObject("data")?.optJSONArray("list") ?: return emptyList()
        val words = JSONArray()
        for (index in 0 until groups.length()) {
            val keywords = groups.optJSONObject(index)?.optJSONArray("keywords") ?: continue
            for (term in 0 until keywords.length()) {
                val word = keywords.optJSONObject(term)?.opt("keyword") as? String ?: continue
                val decoded = word.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                    .replace("&apos;", "'").replace("&#39;", "'").replace("&amp;", "&")
                words.put(JSONObject().put("keyword", decoded))
            }
        }
        return hotWords(words, "keyword")
    }

    private suspend fun get(url: String, userAgent: String? = null): JSONObject = read(
        Request.Builder().url(url).apply {
            if (userAgent != null) header("User-Agent", userAgent)
        }.build(),
    )

    private suspend fun read(request: Request): JSONObject = lxCatalogCall(http, request) { response ->
        if (!response.isSuccessful) throw IOException("热搜 HTTP ${response.code}")
        try {
            JSONObject(response.body.byteStream().readBoundedBytes(LX_SONG_RESPONSE_LIMIT).toString(Charsets.UTF_8))
        } catch (error: JSONException) {
            throw IOException("热搜响应格式异常", error)
        }
    }

    companion object {
        const val DEFAULT_CACHE_TTL_MS = 5 * 60 * 1000L
        val shared: LxHotSearchCatalog by lazy { LxHotSearchCatalog() }
    }
}

internal fun hotWords(rows: JSONArray, field: String, resourceType: String? = null): List<String> =
    (0 until rows.length()).asSequence()
        .mapNotNull(rows::optJSONObject)
        .filter { resourceType == null || it.optString("resourceType") == resourceType }
        .mapNotNull { (it.opt(field) as? String)?.trim() }
        .filter { it.isNotEmpty() && it.length <= 120 && it.none(Char::isISOControl) && !it.equals("null", true) }
        .distinct()
        .take(20)
        .toList()
