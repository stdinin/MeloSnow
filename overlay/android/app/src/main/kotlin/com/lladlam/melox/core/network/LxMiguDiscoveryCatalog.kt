package com.lladlam.melox.core.network

import com.lladlam.melox.core.music.model.*
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

internal data class LxMiguPlaylistCategory(val group: String, val id: String, val name: String)

/**
 * Public discovery endpoints from LX mobile c7ea485, mg/songList.js,
 * mg/leaderboard.js and mg/musicInfo.js (Apache-2.0).
 * No login, private collections, JS sources, audio or lyric requests.
 * These operations are separate from keyword search, as in LX.
 */
internal class LxMiguDiscoveryCatalog(
    client: OkHttpClient = OkHttpClient(),
) {
    private val http = client.newBuilder().cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false).followSslRedirects(false).callTimeout(10, TimeUnit.SECONDS).build()
    private val app = "https://app.c.nf.migu.cn/".toHttpUrl()
    private val detailHost = "https://c.musicapp.migu.cn/".toHttpUrl()
    private val source = LxMiguCatalog.source

    private suspend fun read(url: HttpUrl): JSONObject {
        val request = Request.Builder().url(url)
            .header("User-Agent", "Mozilla/5.0 (iPhone; CPU iPhone OS 13_2_3 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148 Safari/604.1")
            .header("Referer", "https://m.music.migu.cn/").build()
        return lxCatalogCall(http, request) { response ->
            if (!response.isSuccessful) throw IOException("LX mg directory HTTP ${response.code}")
            val root = JSONObject(response.body.byteStream().readBoundedBytes(LX_SONG_RESPONSE_LIMIT).toString(Charsets.UTF_8))
            if (root.optString("code") != "000000") throw IOException("LX mg directory business error")
            root
        }
    }

    suspend fun categories(): List<LxMiguPlaylistCategory> {
        val root = read(app.resolve("pc/v1.0/template/musiclistplaza-taglist/release")!!)
        val groups = root.requiredArray("data")
        return buildList {
            val seen = mutableSetOf<Pair<String, String>>()
            for (i in 0 until groups.length()) {
                val group = groups.optJSONObject(i) ?: continue
                val groupName = if (i == 0) "热门" else group.optJSONObject("header")?.text("title") ?: continue
                val rows = group.requiredArray("content")
                for (j in 0 until rows.length()) {
                    val texts = rows.optJSONObject(j)?.optJSONArray("texts") ?: continue
                    val name = (texts.opt(0) as? String)?.trim()?.takeIf(String::isNotEmpty) ?: continue
                    val id = idText(texts.opt(1)) ?: continue
                    if (seen.add(groupName to id)) add(LxMiguPlaylistCategory(groupName, id, name))
                }
            }
        }
    }

    /** LX's two list templates use the site's fixed 30-card pages, with no real total. */
    suspend fun playlists(
        page: Int,
        tagId: String? = null,
        // Caller owns the query/category-scoped history; do not leak it across different screens.
        seenIds: Set<MusicResourceId> = emptySet(),
    ): MusicPage<MusicPlaylistSummary> {
        require(page > 0)
        require(tagId == null || idText(tagId) == tagId)
        val url = if (tagId == null) {
            app.resolve("pc/bmw/page-data/playlist-square-recommend/v1.0")!!.newBuilder()
                .addQueryParameter("templateVersion", "2").addQueryParameter("pageNo", page.toString())
        } else {
            app.resolve("pc/v1.0/template/musiclistplaza-listbytag/release")!!.newBuilder()
                .addQueryParameter("pageNumber", page.toString()).addQueryParameter("templateVersion", "2")
                .addQueryParameter("tagId", tagId)
        }
        val data = read(url.build()).requiredObject("data")
        val items = mutableListOf<MusicPlaylistSummary>()
        var rawCards = 0
        if (!data.isNull("contents")) {
            fun collect(rows: JSONArray, depth: Int) {
                if (depth > 12) throw IOException("LX mg playlist template too deeply nested")
                for (i in 0 until rows.length()) {
                    val row = rows.optJSONObject(i) ?: continue
                    if (!row.isNull("contents")) {
                        collect(row.requiredArray("contents"), depth + 1)
                    } else if (row.optString("resType") == "2021") {
                        rawCards++
                        val id = idText(row.opt("resId")) ?: continue
                        val title = row.text("txt") ?: continue
                        items += MusicPlaylistSummary(MusicResourceId(source, id), title,
                            artworkUrl = artwork(row.text("img")), description = row.text("txt2"))
                    }
                }
            }
            collect(data.requiredArray("contents"), 0)
        } else {
            val container = data.requiredArray("contentItemList").optJSONObject(1)
                ?: throw IOException("LX mg playlist list missing template")
            val rows = container.requiredArray("itemList")
            rawCards = rows.length()
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val id = idText(row.optJSONObject("logEvent")?.opt("contentId")) ?: continue
                val title = row.text("title") ?: continue
                items += MusicPlaylistSummary(MusicResourceId(source, id), title, artworkUrl = artwork(row.text("imageUrl")))
            }
        }
        // No invented total (LX upstream uses 99999). Short pages may still
        // have a next page; the first truly empty response ends navigation.
        val unique = items.distinctBy { it.id }.filterNot { it.id in seenIds }
        return MusicPage(unique, page, 30, total = null, hasMore = rawCards > 0)
    }

    suspend fun playlistDetail(id: MusicResourceId, page: Int, size: Int): MusicPlaylistDetail = coroutineScope {
        require(id.sourceId == source && idText(id.value) == id.value)
        require(page > 0 && size in 1..50)
        val infoUrl = detailHost.resolve("MIGUM3.0/resource/playlist/v2.0")!!.newBuilder()
            .addQueryParameter("playlistId", id.value).build()
        val songsUrl = app.resolve("MIGUM3.0/resource/playlist/song/v2.0")!!.newBuilder()
            .addQueryParameter("playlistId", id.value).addQueryParameter("pageNo", page.toString())
            .addQueryParameter("pageSize", size.toString()).build()
        val infoRequest = async { read(infoUrl).requiredObject("data") }
        val songsRequest = async { read(songsUrl).requiredObject("data") }
        val info = infoRequest.await()
        val data = songsRequest.await()
        val tracks = parseTracks(data.requiredArray("songList"), page, size, data.optLong("totalCount", -1))
        val title = info.text("title") ?: throw IOException("LX mg missing playlist title")
        val summary = MusicPlaylistSummary(id, title, artworkUrl = artwork(info.optJSONObject("imgItem")?.text("img")),
            creatorName = info.text("ownerName"), description = info.text("summary"),
            trackCount = tracks.total?.takeIf { it in 0..Int.MAX_VALUE }?.toInt(),
            playCount = info.optJSONObject("opNumItem")?.optLong("playNum", -1)?.takeIf { it >= 0 })
        MusicPlaylistDetail(summary, tracks.items, tracks.total, tracks.hasMore)
    }

    // LX's active getBoards uses this static board directory (not its commented-out rank index API).
    fun rankings(): List<MusicRankingSummary> = listOf(
        "27553319" to "新歌榜", "27186466" to "热歌榜", "27553408" to "原创榜",
        "75959118" to "音乐风向榜", "76557036" to "彩铃分贝榜", "76557745" to "会员臻爱榜",
        "23189800" to "港台榜", "23189399" to "内地榜", "19190036" to "欧美榜", "83176390" to "国风金曲榜",
    ).map { (id, title) -> MusicRankingSummary(MusicResourceId(source, id), title) }

    /** Upstream rank endpoint returns the entire list; paginate it locally. */
    suspend fun rankingTracks(id: MusicResourceId, page: Int, size: Int): MusicPage<MusicTrack> {
        require(rankings().any { it.id == id })
        require(page > 0 && size in 1..200)
        val url = app.resolve("MIGUM2.0/v1.0/content/querycontentbyId.do")!!.newBuilder()
            .addQueryParameter("columnId", id.value).addQueryParameter("needAll", "0").build()
        val entries = read(url).requiredObject("columnInfo").requiredArray("contents")
        val raw = JSONArray()
        for (i in 0 until entries.length()) entries.optJSONObject(i)?.optJSONObject("objectInfo")?.let(raw::put)
        val all = parseTracks(raw, 1, raw.length().coerceAtLeast(1), raw.length().toLong()).items
        val from = ((page - 1L) * size).coerceAtMost(all.size.toLong()).toInt()
        val to = (from.toLong() + size).coerceAtMost(all.size.toLong()).toInt()
        return MusicPage(all.subList(from, to), page, size, all.size.toLong(), to < all.size)
    }

    private fun parseTracks(rows: JSONArray, page: Int, size: Int, total: Long): MusicPage<MusicTrack> {
        val normalized = JSONArray()
        for (i in 0 until rows.length()) {
            val item = rows.optJSONObject(i) ?: continue
            val row = JSONObject(item.toString())
            row.text("songName")?.let { row.put("name", it) }
            if (row.isNull("singerList")) row.optJSONArray("artists")?.let { row.put("singerList", it) }
            if (row.isNull("img3") && row.isNull("img2") && row.isNull("img1")) {
                row.optJSONArray("albumImgs")?.optJSONObject(0)?.text("img")?.let { row.put("img1", it) }
            }
            if (row.isNull("duration")) {
                val parts = row.text("length")?.split(':')
                if (parts?.size == 2) {
                    val minutes = parts[0].toLongOrNull()
                    val seconds = parts[1].toLongOrNull()
                    if (minutes != null && minutes in 0..1440 && seconds != null && seconds in 0..59)
                        row.put("duration", minutes * 60 + seconds)
                }
            }
            val formats = row.optJSONArray("audioFormats") ?: row.optJSONArray("newRateFormats")
            if (formats != null) {
                val adapted = JSONArray()
                for (j in 0 until formats.length()) {
                    val format = formats.optJSONObject(j) ?: continue
                    val copy = JSONObject(format.toString())
                    if (copy.isNull("asize")) {
                        val bytes = copy.optLong("size", -1).takeIf { it > 0 }
                            ?: copy.optLong("androidSize", -1).takeIf { it > 0 }
                        bytes?.let { copy.put("asize", it) }
                    }
                    adapted.put(copy)
                }
                row.put("audioFormats", adapted)
            }
            normalized.put(row)
        }
        val data = JSONObject().put("resultList", normalized)
        if (total >= 0) data.put("totalCount", total)
        return LxMiguCatalog.parse(JSONObject().put("code", "000000").put("songResultData", data), page, size)
    }

    private fun JSONObject.requiredObject(key: String) = optJSONObject(key) ?: throw IOException("LX mg missing object $key")
    private fun JSONObject.requiredArray(key: String) = optJSONArray(key) ?: throw IOException("LX mg missing array $key")
    private fun JSONObject.text(key: String) = (opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() && !it.equals("null", true) }
    private fun idText(raw: Any?): String? = when (raw) {
        is String -> raw.trim()
        is Number -> raw.toString()
        else -> null
    }?.takeIf { it != "0" && !it.equals("null", true) && it.matches(Regex("[a-zA-Z0-9_-]{1,100}")) }
    private fun artwork(raw: String?): String? {
        if (raw == null || raw.length > 4096 || raw.any { it.isISOControl() || it == '\\' }) return null
        val url = "https://d.musicapp.migu.cn/".toHttpUrl().resolve(raw) ?: return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        return url.newBuilder().scheme("https").build().toString()
    }
}
