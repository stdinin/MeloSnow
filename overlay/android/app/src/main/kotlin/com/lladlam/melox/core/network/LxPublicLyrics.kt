package com.lladlam.melox.core.network

import com.lladlam.melox.core.lyrics.LrcLyricsParser
import com.lladlam.melox.core.lyrics.LyricsDocument
import com.lladlam.melox.core.music.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

internal class LxPublicLyrics(client: OkHttpClient) {
    private val http = client.newBuilder().cookieJar(okhttp3.CookieJar.NO_COOKIES)
        .followRedirects(false).callTimeout(10, TimeUnit.SECONDS).build()

    private suspend fun read(url: HttpUrl): JSONObject = runInterruptible(Dispatchers.IO) {
        val request = Request.Builder().url(url).build()
        http.newCall(request).execute().use {
            if (!it.isSuccessful) throw IOException("LX 歌词 HTTP " + it.code)
            JSONObject(it.body.string())
        }
    }

    suspend fun kuwo(track: MusicTrack): LyricsDocument {
        require(track.id.sourceId.builtIn == MusicSource.Kuwo)
        val id = requireNotNull(track.id.value.toLongOrNull()?.takeIf { it > 0 })
        val data = read("https://m.kuwo.cn/newh5/singles/songinfoandlrc?musicId=$id".toHttpUrl())
        return kwLyricLines(data)
    }
}

internal fun kwLyricLines(body: JSONObject): LyricsDocument {
    val rows = body.optJSONObject("data")?.optJSONArray("lrclist") ?: return LyricsDocument(emptyList())
    val lines = sortedMapOf<Long, MutableList<String>>()
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: continue
        val seconds = row.optDouble("time", Double.NaN)
        if (seconds !in 0.0..86400.0) continue
        val text = row.optString("lineLyric").replace('\n', ' ').replace('\r', ' ').trim()
        if (text.isEmpty() || row.isNull("lineLyric")) continue
        val group = lines.getOrPut(Math.round(seconds * 1000)) { mutableListOf() }
        if (text !in group) group.add(text)
    }
    fun render(index: Int) = lines.mapNotNull { (time, cells) ->
        cells.getOrNull(index)?.let {
            String.format(Locale.ROOT, "[%02d:%02d.%03d]%s", time / 60000, time / 1000 % 60, time % 1000, it)
        }
    }.joinToString("\n")
    return LrcLyricsParser.parse(render(0), translation = render(1))
}
