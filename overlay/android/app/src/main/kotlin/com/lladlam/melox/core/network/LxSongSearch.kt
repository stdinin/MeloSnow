package com.lladlam.melox.core.network

import com.lladlam.melox.core.music.model.MusicPage
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.provider.kuwo.kwDecodeResponse
import com.lladlam.melox.core.provider.kuwo.kwSearchResult
import com.lladlam.melox.core.provider.kuwo.kwSearchRows
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

internal const val LX_SONG_RESPONSE_LIMIT = 8 * 1024 * 1024

/** LX mobile musicSearch adapters. Never supply playback or library session clients here. */
internal class LxSongSearch(client: OkHttpClient, private val platform: String) {
    private val http = client.newBuilder().cookieJar(CookieJar.NO_COOKIES).followSslRedirects(false)
        .callTimeout(12, TimeUnit.SECONDS).build()

    suspend fun search(query: String, page: Int, size: Int, parse: (JSONObject) -> MusicTrack?): MusicPage<MusicTrack> =
        withContext(Dispatchers.IO) {
            val index = page.coerceAtLeast(1)
            val limit = size.coerceIn(1, 50)
            val term = query.trim()
            if (term.isEmpty()) return@withContext MusicPage<MusicTrack>(emptyList(), index, limit, 0L)
            suspend fun readOnce(): JSONObject = executeSearch(lxSearchRequest(platform, term, index, limit))
            val response = when (platform) {
                "kw" -> kwSearchResult { readOnce() }
                "tx" -> lxQqSearchResult { readOnce() }
                else -> readOnce()
            }
            val (rows, total, count) = lxSearchRows(platform, response)
            val tracks = rows.mapNotNull(parse).distinctBy { it.id }
            MusicPage(tracks, index, limit, total, count > 0 &&
                (total?.let { index.toLong() * limit < it } ?: (count >= limit)))
        }

    // Interrupting a worker thread does not reliably cancel an in-flight OkHttp call.
    // Bind each request to its search coroutine, including retries on the same request path.
    private suspend fun executeSearch(request: Request): JSONObject = suspendCancellableCoroutine { cont ->
        val call = http.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val root = response.use {
                        if (!cont.isActive) return
                        if (!it.isSuccessful) throw IOException("LX $platform HTTP " + it.code)
                        if (platform == "kw") kwDecodeResponse(it.body)
                        else JSONObject(it.body.byteStream().readBoundedBytes(LX_SONG_RESPONSE_LIMIT).toString(Charsets.UTF_8))
                    }
                    if (cont.isActive) cont.resume(root)
                } catch (error: Exception) {
                    if (cont.isActive) cont.resumeWithException(error)
                }
            }
        })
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
        "tx" -> return lxQqSongSearchRequest(query, page, limit)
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
            val result = lxQqSongRows(root)
            list = result.first
            total = result.second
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
