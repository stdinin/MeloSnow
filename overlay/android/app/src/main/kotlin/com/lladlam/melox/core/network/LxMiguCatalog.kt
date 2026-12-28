package com.lladlam.melox.core.network

import com.lladlam.melox.core.music.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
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
    private val artworkBase = "https://d.musicapp.migu.cn/".toHttpUrl()

    private fun JSONObject.cleanText(key: String): String? =
        (opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() && !it.equals("null", true) }

    private fun JSONObject.cleanId(key: String): String? =
        when (val value = opt(key)) {
            is Number -> value.toString()
            is String -> value.trim()
            else -> null
        }?.takeIf { validId.matches(it) && it != "0" && !it.equals("null", true) }

    private fun artworkUrl(raw: String): String? {
        if (raw.length > 4096 || raw.any { it.isISOControl() || it == '\\' }) return null
        val url = artworkBase.resolve(raw) ?: return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        return url.newBuilder().scheme("https").build().toString()
    }

    private fun qualityFormats(row: JSONObject): Map<AudioQualityTier, Long?> = buildMap {
        val formats = row.optJSONArray("audioFormats") ?: return@buildMap
        for (index in 0 until formats.length()) {
            val format = formats.optJSONObject(index) ?: continue
            val quality = when (format.optString("formatType")) {
                "PQ" -> AudioQualityTier.Standard
                "HQ" -> AudioQualityTier.High
                "SQ" -> AudioQualityTier.Lossless
                "ZQ", "ZQ24" -> AudioQualityTier.HiResolution
                else -> continue
            }
            val size = format.optLong("asize").takeIf { it > 0L }
                ?: format.optLong("isize").takeIf { it > 0L }
            if (get(quality) == null) put(quality, size)
        }
    }

    // Store the advertised lyric addresses only; search never fetches these resources.
    private fun JSONObject.lyricUrl(key: String): String? =
        cleanText(key)?.takeIf { it.length <= 4096 && it.none(Char::isISOControl) }
    private val http by lazy {
        OkHttpClient.Builder().cookieJar(okhttp3.CookieJar.NO_COOKIES)
            .followRedirects(false).followSslRedirects(false).callTimeout(10, TimeUnit.SECONDS).build()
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
        if (keys.size != 2 || !keys.all { validId.matches(it) && !it.equals("null", true) }) return null
        return keys[0] to keys[1]
    }

    suspend fun search(query: String, page: Int, size: Int): MusicPage<MusicTrack> =
        search(query, page, size, http)

    // Separate overload for isolated transport tests; production uses the anonymous client above.
    internal suspend fun search(query: String, page: Int, size: Int, client: OkHttpClient): MusicPage<MusicTrack> {
        require(page > 0 && size in 1..50)
        if (query.isBlank()) return MusicPage(emptyList(), page, size, 0)
        return withContext(Dispatchers.IO) {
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
            parse(executeSearch(client, request), page, size)
        }
    }

    // As in LxSongSearch, an interrupted worker alone cannot guarantee that OkHttp stops.
    private suspend fun executeSearch(client: OkHttpClient, request: Request): JSONObject =
        suspendCancellableCoroutine { cont ->
            val call = client.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val result = response.use {
                            if (!cont.isActive) return
                            if (!it.isSuccessful) throw IOException("咪咕搜索 HTTP " + it.code)
                            JSONObject(it.body.byteStream().readBoundedBytes(LX_SONG_RESPONSE_LIMIT).toString(Charsets.UTF_8))
                        }
                        if (cont.isActive) cont.resume(result)
                    } catch (error: Exception) {
                        if (cont.isActive) cont.resumeWithException(error)
                    }
                }
            })
        }

    fun parse(root: JSONObject, page: Int, size: Int): MusicPage<MusicTrack> {
        if (root.optString("code") != "000000") throw IOException("咪咕搜索未返回有效结果")
        if (root.isNull("songResultData")) return MusicPage(emptyList(), page, size, 0)
        val data = root.optJSONObject("songResultData") ?: throw IOException("咪咕搜索结果格式异常")
        val groups = if (data.isNull("resultList")) JSONArray() else
            data.optJSONArray("resultList") ?: throw IOException("咪咕搜索列表格式异常")
        val seen = mutableSetOf<String>()
        var rawCount = 0
        val rows = buildList {
            for (i in 0 until groups.length()) {
                val group = groups.optJSONArray(i) ?: JSONArray().put(groups.opt(i))
                rawCount += group.length()
                for (j in 0 until group.length()) {
                    val row = group.optJSONObject(j) ?: continue
                    val song = row.cleanId("songId") ?: continue
                    val copyright = row.cleanId("copyrightId") ?: continue
                    val title = row.cleanText("name") ?: continue
                    if (!seen.add(copyright)) continue
                    val singers = row.optJSONArray("singerList") ?: JSONArray()
                    val artists = (0 until singers.length()).mapNotNull { index ->
                        val singer = singers.optJSONObject(index) ?: return@mapNotNull null
                        val name = singer.cleanText("name") ?: return@mapNotNull null
                        MusicArtistRef(id = singer.cleanId("id")?.let { MusicResourceId(source, it) }, name = name)
                    }
                    val image = sequenceOf("img3", "img2", "img1").mapNotNull { row.cleanText(it) }
                        .mapNotNull(::artworkUrl).firstOrNull()
                    val album = row.cleanText("album")?.let {
                        MusicAlbumRef(row.cleanId("albumId")?.let { key -> MusicResourceId(source, key) }, it)
                    }
                    val formats = qualityFormats(row)
                    val bestQuality = formats.keys.maxByOrNull { it.ordinal }
                    val bestBitrate = when (bestQuality) {
                        AudioQualityTier.Standard -> 128_000
                        AudioQualityTier.High -> 320_000
                        else -> null // FLAC has no fixed advertised bitrate.
                    }
                    add(MusicTrack(MusicResourceId(source, "$song.$copyright"), title, artists, album, image,
                        row.optLong("duration").takeIf { it in 1L..86400L }?.times(1000L),
                        providerMetadata = ProviderTrackMetadata.Migu(
                            audioFormats = formats,
                            lrcUrl = row.lyricUrl("lrcUrl"),
                            mrcUrl = row.lyricUrl("mrcurl") ?: row.lyricUrl("mrcUrl"),
                            trcUrl = row.lyricUrl("trcUrl"),
                        ),
                        bestQuality = bestQuality, bestBitrate = bestBitrate, isrc = lxRecordingCode(row)))
                }
            }
        }
        val total = data.optLong("totalCount", -1L).takeIf { it > 0L || (it == 0L && rawCount == 0) }
        return MusicPage(rows, page, size, total, rawCount > 0 &&
            (total?.let { page.toLong() * size < it } ?: (groups.length() >= size || rawCount >= size)))
    }
}
