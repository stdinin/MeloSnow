package com.lladlam.melox.core.provider.kuwo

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

/** Public LX kw catalog. Keep account-bound collections in KuwoPlaylistClient. */
internal class LxKuwoCatalog(client: OkHttpClient, private val parse: (JSONObject) -> MusicTrack?) {
    private val http = client.newBuilder().cookieJar(CookieJar.NO_COOKIES).callTimeout(12, TimeUnit.SECONDS).build()

    private suspend fun read(url: HttpUrl): JSONObject = runInterruptible(Dispatchers.IO) {
        http.newCall(Request.Builder().url(url).build()).execute().use {
            if (!it.isSuccessful) throw IOException("LX kw HTTP " + it.code)
            val value = it.body.string().trimStart()
            JSONObject(if (value.startsWith("{'")) KuwoJsonNormalizer.normalize(value) else value)
        }
    }

    suspend fun album(row: MusicAlbumSummary, page: Int, size: Int): MusicAlbumDetail {
        require(row.id.sourceId.builtIn == MusicSource.Kuwo)
        val body = read(kwWindow("https://search.kuwo.cn/r.s", page, size)
            .addQueryParameter("stype", "albuminfo").addQueryParameter("albumid", kwId(row.id.value))
            .addQueryParameter("encoding", "utf8").addQueryParameter("rformat", "json").build())
        val tracks = kwTracks(body, row).mapNotNull(parse)
        val total = body.optLong("songnum", -1L).takeIf { it >= 0L }
        return MusicAlbumDetail(row, tracks, total, tracks.isNotEmpty() &&
            (total?.let { page.toLong() * size < it } ?: (tracks.size >= size)))
    }
}

internal fun kwId(raw: String): String {
    require(raw.toLongOrNull()?.let { it > 0 && it.toString() == raw } == true)
    return raw
}

internal fun kwWindow(endpoint: String, page: Int, size: Int): HttpUrl.Builder {
    require(page > 0 && size in 1..1000)
    return endpoint.toHttpUrl().newBuilder().addQueryParameter("pn", (page - 1).toString())
        .addQueryParameter("rn", size.toString())
}

internal fun kwTracks(body: JSONObject, album: MusicAlbumSummary? = null): List<JSONObject> = buildList {
    val rows = body.getJSONArray("musiclist")
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: continue
        val id = row.optString("id").removePrefix("MUSIC_").toLongOrNull()?.takeIf { it > 0L } ?: continue
        add(JSONObject().put("MUSICRID", "MUSIC_$id").put("SONGNAME", row.optString("name"))
            .put("ARTIST", row.optString("artist")).put("DURATION", row.optString("duration"))
            .put("ALBUM", album?.title ?: row.optString("album"))
            .put("ALBUMID", album?.id?.value ?: row.optString("albumid"))
            .put("FORMATS", row.optString("formats")).put("N_MINFO", row.optString("N_MINFO")))
    }
}
