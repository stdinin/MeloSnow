package com.lladlam.melox.core.network

import com.lladlam.melox.core.music.model.MusicPage
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.provider.kuwo.kwDecodeResponse
import com.lladlam.melox.core.provider.kuwo.kwSearchResult
import com.lladlam.melox.core.provider.kuwo.kwSearchRows
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

/** LX mobile musicSearch adapters. Never supply playback or library session clients here. */
internal class LxSongSearch(client: OkHttpClient, private val platform: String) {
    private val http = client.newBuilder().cookieJar(CookieJar.NO_COOKIES).followSslRedirects(false)
        .callTimeout(12, TimeUnit.SECONDS).build()

    suspend fun search(query: String, page: Int, size: Int, parse: (JSONObject) -> MusicTrack?): MusicPage<MusicTrack> =
        runInterruptible(Dispatchers.IO) {
            val index = page.coerceAtLeast(1)
            val limit = size.coerceIn(1, 50)
            val term = query.trim()
            if (term.isEmpty()) return@runInterruptible MusicPage<MusicTrack>(emptyList(), index, limit, 0L)
            val request = lxSearchRequest(platform, term, index, limit)
            fun readOnce(): JSONObject = http.newCall(request).execute().use {
                if (!it.isSuccessful) throw IOException("LX $platform HTTP " + it.code)
                if (platform == "kw") kwDecodeResponse(it.body) else JSONObject(it.body.string())
            }
            val response = if (platform == "kw") kwSearchResult(::readOnce) else readOnce()
            val (rows, total, count) = lxSearchRows(platform, response)
            val tracks = rows.mapNotNull(parse).distinctBy { it.id }
            MusicPage(tracks, index, limit, total, count > 0 &&
                (total?.let { index.toLong() * limit < it } ?: (count >= limit)))
        }
}

internal fun lxSearchRequest(platform: String, query: String, page: Int, limit: Int): Request {
    require(page > 0 && limit in 1..50 && query.isNotBlank())
    val builder = Request.Builder()
    when (platform) {
        "kw" -> builder.url(("https://search.kuwo.cn/r.s?client=kt&ft=music&cluster=0&encoding=utf8&rformat=json&newver=1&vermerge=1&mobi=1&issubtitle=1" +
            "&uid=794762570&ver=kwplayer_ar_9.2.2.1&vipver=1&show_copyright_off=1&strategy=2012")
            .toHttpUrl().newBuilder().addQueryParameter("all", query)
            .addQueryParameter("pn", (page-1).toString()).addQueryParameter("rn", limit.toString()).build())
        "kg" -> builder.url("https://songsearch.kugou.com/song_search_v2?userid=0&clientver=&platform=WebFilter&filter=2&iscorrection=1&area_code=1&privilege_filter=0"
            .toHttpUrl().newBuilder().addQueryParameter("keyword", query)
            .addQueryParameter("page", page.toString()).addQueryParameter("pagesize", limit.toString()).build())
        "tx" -> {
            val module = "music.search.SearchCgiService"
            val param = JSONObject().put("grp", 1).put("query", query).put("search_type", 0)
                .put("num_per_page", limit).put("page_num", page).put("remoteplace", "txt.newclient.top")
                .put("searchid", UUID.randomUUID().toString().replace("-", "").uppercase() + (10000..99999).random())
            val payload = JSONObject().put("comm", JSONObject().put("uin", 0).put("ct", 11).put("cv", 0))
                .put(module, JSONObject().put("module", module).put("method", "DoSearchForQQMusicDesktop").put("param", param))
            builder.url("https://u.y.qq.com/cgi-bin/musicu.fcg").header("Referer", "https://y.qq.com/")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        }
        else -> throw IllegalArgumentException("Unsupported LX platform: $platform")
    }
    return builder.build()
}

internal fun lxSearchRows(platform: String, root: JSONObject): Triple<List<JSONObject>, Long?, Int> {
    val list: JSONArray
    val total: Long
    when (platform) {
        "kw" -> {
            total = root.optLong("TOTAL", -1L)
            list = kwSearchRows(root)
        }
        "kg" -> {
            if (root.optInt("error_code", 0) != 0) throw IOException("LX kg 搜索失败")
            val data = root.getJSONObject("data")
            list = data.getJSONArray("lists")
            total = data.optLong("total", -1L)
        }
        "tx" -> {
            val result = root.optJSONObject("music.search.SearchCgiService") ?: root.optJSONObject("req") ?: root.getJSONObject("req_0")
            if (root.optInt("code", 0) != 0 || result.optInt("code", 0) != 0) throw IOException("LX tx 搜索失败")
            val data = result.getJSONObject("data")
            val body = data.getJSONObject("body")
            list = body.optJSONObject("song")?.optJSONArray("list") ?: body.getJSONArray("item_song")
            total = data.optJSONObject("meta")?.optLong("sum", -1L) ?: -1L
        }
        else -> throw IllegalArgumentException(platform)
    }
    val rows = buildList {
        for (i in 0 until list.length()) {
            val row = list.optJSONObject(i) ?: continue
            add(if (platform == "kg") lxKugouRow(row) else row)
            val group = (if (platform == "kg") row.optJSONArray("Grp") ?: row.optJSONArray("grp")
                else row.optJSONArray("grp")) ?: continue
            for (j in 0 until group.length()) group.optJSONObject(j)?.let { add(if (platform == "kg") lxKugouRow(it) else it) }
        }
    }
    // Grouped versions are extra tracks, not additional positions in the upstream page.
    return Triple(rows, total.takeIf { it >= 0 }, list.length())
}

// LX kg musicSearch.filterData uses the original title plus edition and ordered singer credits.
private fun lxKugouRow(raw: JSONObject): JSONObject {
    // A grouped version is a sibling result, not a fallback field source.
    val row = JSONObject()
    raw.keys().forEach { key ->
        if (!key.equals("grp", ignoreCase = true)) row.put(key, raw.opt(key))
    }
    fun clean(value: Any?) = (value as? String)?.replace(Regex("(?i)</?em>"), "")?.trim().orEmpty()
    val title = clean(row.opt("OriSongName")).ifBlank { clean(row.opt("SongName")) }
    val suffix = clean(row.opt("Suffix"))
    if (title.isNotEmpty()) row.put("SongName", if (suffix.isEmpty() || title.endsWith(suffix, true))
        title else "$title $suffix")
    val singers = row.optJSONArray("Singers") ?: return row
    val names = (0 until singers.length()).mapNotNull { index ->
        val singer = singers.optJSONObject(index) ?: return@mapNotNull null
        clean(singer.opt("name")).ifBlank { clean(singer.opt("Name")) }.takeIf(String::isNotEmpty)
    }
    if (names.isNotEmpty()) row.put("SingerName", names.joinToString(" / "))
    return row
}
