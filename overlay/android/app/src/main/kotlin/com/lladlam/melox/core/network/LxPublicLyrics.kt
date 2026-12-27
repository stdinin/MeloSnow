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

    suspend fun kugou(track: MusicTrack): LyricsDocument {
        require(track.id.sourceId.builtIn == MusicSource.Kugou)
        val hash = (track.providerMetadata as? ProviderTrackMetadata.Kugou)?.hash ?: track.id.value
        require(hash.isNotBlank())
        val search = "https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&lrctxt=1".toHttpUrl()
            .newBuilder().addQueryParameter("keyword", track.title).addQueryParameter("hash", hash)
            .addQueryParameter("timelength", (track.durationMs ?: 0L).toString()).build()
        val candidate = read(search).optJSONArray("candidates")?.optJSONObject(0)
            ?: return LyricsDocument(emptyList())
        val key = candidate.getString("accesskey")
        val id = candidate.getString("id")
        require(id.isNotBlank() && key.isNotBlank())
        val rich = candidate.optInt("krctype") == 1 && candidate.optInt("contenttype") != 1
        for (format in if (rich) listOf("krc", "lrc") else listOf("lrc")) {
            val url = "https://lyrics.kugou.com/download?ver=1&client=pc&charset=utf8".toHttpUrl()
                .newBuilder().addQueryParameter("id", id).addQueryParameter("accesskey", key)
                .addQueryParameter("fmt", format).build()
            try {
                val payload = read(url)
                val content = payload.getString("content")
                val lyrics = if (format == "krc" && payload.optInt("contenttype") != 1)
                    com.lladlam.melox.core.lyrics.KugouKrcLyricsParser.decodeAndParse(content)
                else LrcLyricsParser.parse(String(java.util.Base64.getDecoder().decode(content), Charsets.UTF_8))
                if (lyrics != null && lyrics.lines.isNotEmpty()) return lyrics
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException || e is InterruptedException || format == "lrc") throw e
            }
        }
        return LyricsDocument(emptyList())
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
    var chronological = true
    var lastTime = -1L
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: continue
        val seconds = row.optDouble("time", Double.NaN)
        if (seconds !in 0.0..86400.0) continue
        val text = row.optString("lineLyric").replace('\n', ' ').replace('\r', ' ').trim()
        if (text.isEmpty() || row.isNull("lineLyric")) continue
        val time = Math.round(seconds * 1000)
        if (time < lastTime) chronological = false
        lastTime = time
        val group = lines.getOrPut(time) { mutableListOf() }
        if (text !in group) group.add(text)
    }

    val groups = lines.entries.toList()
    // LX's older Kuwo lrclist format timestamps the translation of one line
    // at the NEXT line's start. In a complete bilingual sequence the first
    // and last groups are singletons and intervening groups hold translation
    // followed by original. Do not apply this to irregular/same-time lyrics.
    val translatedAtNextStart = chronological && groups.size >= 3 &&
        groups.first().value.size == 1 && groups.last().value.size == 1 &&
        groups.subList(1, groups.lastIndex).all { it.value.size == 2 }
    val aligned = if (translatedAtNextStart) {
        groups.dropLast(1).mapIndexed { index, (time, cells) ->
            time to listOf(cells.last(), groups[index + 1].value.first())
        }
    } else {
        groups.map { (time, cells) -> time to cells }
    }
    fun render(index: Int) = aligned.mapNotNull { (time, cells) ->
        cells.getOrNull(index)?.let {
            String.format(Locale.ROOT, "[%02d:%02d.%03d]%s", time / 60000, time / 1000 % 60, time % 1000, it)
        }
    }.joinToString("\n")
    return LrcLyricsParser.parse(render(0), translation = render(1))
}
