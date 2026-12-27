package com.lladlam.melox.core.network

import com.lladlam.melox.core.music.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

// Kotlin adaptation of lx-music-mobile c7ea485, musicSdk/mg/musicSearch.js (Apache-2.0).
// Only public metadata. The search transport never requests audio or sees user credentials.
internal object LxMiguCatalog {
    val source = requireNotNull(SourceId.parse("migu"))
    private val validId = Regex("[a-zA-Z0-9_-]{1,100}")
    private val http by lazy {
        OkHttpClient.Builder().cookieJar(okhttp3.CookieJar.NO_COOKIES)
            .followRedirects(false).callTimeout(10, TimeUnit.SECONDS).build()
    }

    fun keyword(raw: String): String? {
        val text = raw.trim()
        val prefix = listOf("mg:", "mg：", "咪咕:", "咪咕：").firstOrNull { text.startsWith(it, true) }
            ?: return null
        return text.drop(prefix.length).trim()
    }

    fun suggestion(raw: String): String? {
        val text = raw.trim()
        if (text.isBlank() || keyword(text) != null || text.contains("://")) return null
        return "咪咕：$text"
    }

    fun ids(id: MusicResourceId): Pair<String, String>? {
        if (id.sourceId != source) return null
        val keys = id.value.split('.')
        if (keys.size != 2 || !keys.all { validId.matches(it) }) return null
        return keys[0] to keys[1]
    }

    suspend fun search(query: String, page: Int, size: Int): MusicPage<MusicTrack> {
        require(page > 0 && size in 1..50)
        if (query.isBlank()) return MusicPage(emptyList(), page, size, 0)
        return runInterruptible(Dispatchers.IO) {
            val url = "https://jadeite.migu.cn/music_search/v3/search/searchAll?isCorrect=0&isCopyright=1&sort=0&sid=USS".toHttpUrl()
                .newBuilder().addQueryParameter("text", query).addQueryParameter("pageNo", page.toString())
                .addQueryParameter("pageSize", size.toString())
                .addQueryParameter("searchSwitch", """{"song":1,"album":0,"singer":0,"tagSong":1,"mvSong":0,"bestShow":1,"songlist":0,"lyricSong":0}""").build()
            val timestamp = System.currentTimeMillis().toString()
            val device = "963B7AA0D21511ED807EE5846EC87D20"
            val input = query + "6cdc72a439cef99a3418d2a78aa28c73yyapp2d16148780a1dcc7408e06336b98cfd50" + device + timestamp
            val sign = java.security.MessageDigest.getInstance("MD5").digest(input.toByteArray())
                .joinToString("") { "%02x".format(it) }
            val request = Request.Builder().url(url).header("uiVersion", "A_music_3.6.1")
                .header("deviceId", device).header("timestamp", timestamp).header("sign", sign)
                .header("channel", "0146921").header("User-Agent", "Mozilla/5.0 (Linux; Android 11)").build()
            http.newCall(request).execute().use {
                if (!it.isSuccessful) throw IOException("咪咕搜索 HTTP " + it.code)
                parse(JSONObject(it.body.string()), page, size)
            }
        }
    }

    fun parse(root: JSONObject, page: Int, size: Int): MusicPage<MusicTrack> {
        if (root.optString("code") != "000000") throw IOException("咪咕搜索未返回有效结果")
        val data = root.optJSONObject("songResultData") ?: return MusicPage(emptyList(), page, size, 0)
        val groups = data.optJSONArray("resultList") ?: JSONArray()
        val seen = mutableSetOf<String>()
        val rows = buildList {
            for (i in 0 until groups.length()) {
                val group = groups.optJSONArray(i) ?: JSONArray().put(groups.opt(i))
                for (j in 0 until group.length()) {
                    val row = group.optJSONObject(j) ?: continue
                    val song = row.optString("songId")
                    val copyright = row.optString("copyrightId")
                    val title = row.optString("name").trim()
                    if (row.isNull("songId") || row.isNull("copyrightId") || row.isNull("name") ||
                        !validId.matches(song) || !validId.matches(copyright) || title.isBlank() || !seen.add(copyright)) continue
                    val singers = row.optJSONArray("singerList") ?: JSONArray()
                    val artists = (0 until singers.length()).mapNotNull { index ->
                        singers.optJSONObject(index)?.optString("name")?.takeIf { it.isNotBlank() }?.let { MusicArtistRef(name = it) }
                    }
                    val image = sequenceOf("img3", "img2", "img1").map { row.optString(it) }
                        .firstOrNull { it.startsWith("https://") }
                    val album = row.optString("album").takeIf { it.isNotBlank() }?.let {
                        MusicAlbumRef(row.optString("albumId").takeIf(validId::matches)?.let { key -> MusicResourceId(source, key) }, it)
                    }
                    add(MusicTrack(MusicResourceId(source, "$song.$copyright"), title, artists, album, image,
                        row.optLong("duration").takeIf { it in 1L..86400L }?.times(1000L), isrc = lxRecordingCode(row)))
                }
            }
        }
        val total = data.optLong("totalCount", -1L).takeIf { it >= 0L }
        return MusicPage(rows, page, size, total, rows.isNotEmpty() &&
            (total?.let { page.toLong() * size < it } ?: (groups.length() >= size)))
    }
}
