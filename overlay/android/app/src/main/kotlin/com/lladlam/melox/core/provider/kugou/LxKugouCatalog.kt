package com.lladlam.melox.core.provider.kugou

import com.lladlam.melox.core.music.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

internal class LxKugouCatalog(client: OkHttpClient, private val parse: (JSONObject) -> MusicTrack?) {
    private val http = client.newBuilder().cookieJar(CookieJar.NO_COOKIES).callTimeout(12, TimeUnit.SECONDS).build()

    private suspend fun read(url: HttpUrl): JSONObject = runInterruptible(Dispatchers.IO) {
        http.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("LX kg HTTP " + response.code)
            val body = JSONObject(response.body.string())
            if (body.optInt("errcode", 0) != 0 || body.optInt("status", 1) != 1)
                throw IOException("LX kg 目录请求失败")
            body.getJSONObject("data")
        }
    }

    suspend fun charts(page: Int, size: Int): MusicPage<MusicRankingSummary> {
        require(page > 0 && size in 1..200)
        val data = read("https://mobilecdnbj.kugou.com/api/v5/rank/list?version=9108&plat=0&showtype=2&parentid=0&apiver=6&area_code=1&withsong=1".toHttpUrl())
        return kgCharts(data, page, size)
    }

    suspend fun tracks(kind: String, id: MusicResourceId, page: Int, size: Int): MusicPage<MusicTrack> {
        val data = read(kgCollectionUrl(kind, id, page, size))
        val rows = data.getJSONArray("info")
        val tracks = buildList {
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                if (row.optString("album_name").isBlank() && row.has("remark")) row.put("album_name", row.optString("remark"))
                parse(row)?.let { add(it) }
            }
        }
        if (rows.length() > 0 && tracks.isEmpty()) throw IOException("LX kg 缺少可识别的曲目标识")
        val total = data.optLong("total", -1L).takeIf { it >= 0 }
        return MusicPage(tracks, page, size, total, rows.length() > 0 &&
            (total?.let { page.toLong() * size < it } ?: (rows.length() >= size)))
    }
}

internal fun kgCollectionUrl(kind: String, id: MusicResourceId, page: Int, size: Int): HttpUrl {
    require(id.sourceId.builtIn == MusicSource.Kugou && page > 0 && size in 1..200)
    val key = requireNotNull(id.value.toLongOrNull()?.takeIf { it > 0L }).toString()
    val base = when (kind) {
        "rank" -> "https://mobilecdnbj.kugou.com/api/v3/rank/song?version=9108&ranktype=1&plat=0&area_code=1&with_res_tag=0&show_portrait_mv=1"
        "album" -> "https://mobiles.kugou.com/api/v3/album/song?version=9108&plat=0&area_code=0&with_res_tag=0"
        "singer" -> "https://mobiles.kugou.com/api/v5/singer/song"
        else -> throw IllegalArgumentException(kind)
    }
    return base.toHttpUrl().newBuilder().addQueryParameter(kind + "id", key)
        .addQueryParameter("page", page.toString()).addQueryParameter("pagesize", size.toString()).build()
}

internal fun kgCharts(data: JSONObject, page: Int, size: Int): MusicPage<MusicRankingSummary> {
    require(page > 0 && size in 1..200)
    val rows = data.getJSONArray("info")
    val charts = (0 until rows.length()).mapNotNull { i ->
        val row = rows.optJSONObject(i) ?: return@mapNotNull null
        if (row.optInt("isvol", 1) != 1) return@mapNotNull null
        val id = row.optLong("rankid", 0).takeIf { it > 0 } ?: return@mapNotNull null
        val title = row.optString("rankname").trim().takeIf { it.isNotBlank() } ?: return@mapNotNull null
        MusicRankingSummary(MusicResourceId(MusicSource.Kugou, id.toString()), title,
            row.optString("imgurl").replace("{size}", "480").takeIf { it.startsWith("https://") })
    }.distinctBy { it.id }
    val offset = ((page - 1L) * size).coerceAtMost(charts.size.toLong()).toInt()
    return MusicPage(charts.drop(offset).take(size), page, size, charts.size.toLong())
}
