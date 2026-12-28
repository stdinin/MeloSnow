package com.lladlam.melox.core.provider.kugou

import com.lladlam.melox.core.music.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import com.lladlam.melox.core.network.lxCatalogCall
import com.lladlam.melox.core.network.readBoundedBytes
import com.lladlam.melox.core.network.LX_SONG_RESPONSE_LIMIT
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.json.JSONArray
import java.io.IOException
import java.util.concurrent.TimeUnit

internal class LxKugouCatalog(
    client: OkHttpClient,
    private val source: MusicSource,
    private val parse: (JSONObject) -> MusicTrack?,
) {
    constructor(client: OkHttpClient, parse: (JSONObject) -> MusicTrack?) :
        this(client, MusicSource.Kugou, parse)

    init {
        require(source == MusicSource.Kugou || source == MusicSource.KugouLite)
    }

    private val http = client.newBuilder().cookieJar(CookieJar.NO_COOKIES).followSslRedirects(false).callTimeout(12, TimeUnit.SECONDS).build()

    private suspend fun read(url: HttpUrl, nested: Boolean = true): JSONObject =
        lxCatalogCall(http, Request.Builder().url(url).build()) { response ->
            if (!response.isSuccessful) throw IOException("LX kg HTTP " + response.code)
            val body = try {
                JSONObject(response.body.byteStream().readBoundedBytes(LX_SONG_RESPONSE_LIMIT).toString(Charsets.UTF_8))
            } catch (error: org.json.JSONException) {
                throw IOException("LX kg 目录响应格式异常", error)
            }
            if (body.optInt("errcode", 0) != 0 || body.optInt("status", 1) != 1)
                throw IOException("LX kg 目录请求失败")
            if (nested) body.optJSONObject("data") ?: throw IOException("LX kg 目录缺少 data") else body
        }

    private val specialEndpoint = "https://www2.kugou.kugou.com/yueku/v9/special/getSpecial"

    suspend fun categories(): Map<String, Long> {
        val tags = read("$specialEndpoint?is_smarty=1".toHttpUrl()).optJSONObject("tagids") ?: return emptyMap()
        val entries = linkedMapOf<String, Long>()
        for (group in tags.keys()) {
            val rows = tags.optJSONObject(group)?.optJSONArray("data") ?: continue
            for (index in 0 until rows.length()) {
                val item = rows.optJSONObject(index) ?: continue
                val name = item.optString("name").trim()
                val id = item.optLong("id")
                if (id > 0 && name.isNotBlank() && name !in entries && name != "推荐歌单" && name != "排行榜")
                    entries[name] = id
            }
        }
        return entries
    }

    suspend fun specials(id: Long? = null, page: Int = 1): MusicPage<MusicPlaylistSummary> {
        require((id == null || id > 0) && page > 0)
        val url = "$specialEndpoint?is_ajax=1&cdn=cdn&t=5".toHttpUrl().newBuilder()
            .addQueryParameter("c", id?.toString().orEmpty())
            .addQueryParameter("p", page.toString()).build()
        val rows = read(url, nested = false).optJSONArray("special_db") ?: JSONArray()
        return MusicPage(kgSpecials(rows, source), page, 20, hasMore = rows.length() > 0)
    }

    suspend fun home(lists: Int, songs: Int, ranks: Int) = kotlinx.coroutines.coroutineScope {
        suspend fun <T> section(limit: Int, load: suspend (Int) -> List<T>): Result<List<T>>? {
            if (limit <= 0) return null
            return try {
                Result.success(load(limit.coerceAtMost(200)).take(limit))
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Result.failure(failure)
            }
        }
        val recommended = async { section(lists) { specials().items } }
        val latest = async { section(songs) {
            // LX kg 华语新歌榜
            tracks("rank", MusicResourceId(source, "31308"), 1, it).items
        } }
        val top = async { section(ranks) { charts(1, it).items } }
        val sections = listOfNotNull(recommended.await(), latest.await(), top.await())
        if (sections.isNotEmpty() && sections.all { it.isFailure }) throw sections.first().exceptionOrNull()!!
        MusicHomeFeed(recommended.await()?.getOrNull().orEmpty(), latest.await()?.getOrNull().orEmpty(),
            top.await()?.getOrNull().orEmpty())
    }

    suspend fun artists(query: String, page: Int, size: Int,
        parseArtist: (JSONObject) -> MusicArtistSummary?): MusicPage<MusicArtistSummary> {
        require(page >= 1 && size in 1..200)
        if (query.isBlank()) return MusicPage(emptyList(), page, size, 0L)
        // This directory can ignore page. Slice a single bounded result locally.
        val url = "https://mobilecdn.kugou.com/api/v3/search/singer?format=json&page=1&pagesize=10"
            .toHttpUrl().newBuilder().addQueryParameter("keyword", query.trim()).build()
        val body = read(url, nested = false)
        val rows = body.optJSONArray("data") ?: body.getJSONObject("data").getJSONArray("info")
        val hits = (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.let(parseArtist) }
            .filter { (it.id.value.toLongOrNull() ?: 0) > 0 }.distinctBy { it.id }.take(10)
        val start = ((page - 1L) * size).coerceAtMost(hits.size.toLong()).toInt()
        return MusicPage(hits.drop(start).take(size), page, size, hits.size.toLong())
    }

    suspend fun albums(query: String, page: Int, size: Int,
        parseAlbum: (JSONObject) -> MusicAlbumSummary?): MusicPage<MusicAlbumSummary> {
        require(page >= 1 && size in 1..200)
        if (query.isBlank()) return MusicPage(emptyList(), page, size, 0L)
        val url = "https://msearch.kugou.com/api/v3/search/album?version=9108&iscorrection=1&plat=0&sver=2&with_res_tag=0"
            .toHttpUrl().newBuilder().addQueryParameter("keyword", query.trim())
            .addQueryParameter("page", page.toString()).addQueryParameter("pagesize", size.toString()).build()
        val data = read(url)
        val rows = data.getJSONArray("info")
        val items = (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.let(parseAlbum) }
            .filter { (it.id.value.toLongOrNull() ?: 0) > 0 }.distinctBy { it.id }
        val total = data.optLong("total", -1L).takeIf { it >= 0 }
        return MusicPage(items, page, size, total, rows.length() > 0 &&
            (total?.let { page.toLong() * size < it } ?: (rows.length() >= size)))
    }

    suspend fun searchPlaylists(query: String, page: Int, size: Int): MusicPage<MusicPlaylistSummary> {
        require(page >= 1 && size in 1..200)
        if (query.isBlank()) return MusicPage(emptyList(), page, size, 0L)
        val url = "https://msearchretry.kugou.com/api/v3/search/special?showtype=10&filter=0&version=7910&sver=2"
            .toHttpUrl().newBuilder().addQueryParameter("keyword", query.trim())
            .addQueryParameter("page", page.toString()).addQueryParameter("pagesize", size.toString()).build()
        val data = read(url)
        val rows = data.optJSONArray("info") ?: JSONArray()
        val total = data.optLong("total", -1L).takeIf { it >= 0 }
        return MusicPage(kgSpecials(rows, source), page, size, total, rows.length() > 0 &&
            (total?.let { page.toLong() * size < it } ?: (rows.length() >= size)))
    }

    suspend fun playlist(row: MusicPlaylistSummary, page: Int, size: Int) = withContext(Dispatchers.IO) {
        require(page > 0 && size in 1..200)
        val id = kgPublicId(row, source)
        val url = "https://www2.kugou.kugou.com/yueku/v9/special/single/$id-5-9999.html"
        lxCatalogCall(http, Request.Builder().url(url).build()) { response ->
            if (!response.isSuccessful) throw IOException("LX kg HTTP " + response.code)
            val rows = kgSpecialRows(response.body.byteStream().readBoundedBytes(LX_SONG_RESPONSE_LIMIT).toString(Charsets.UTF_8))
            val start = ((page - 1L) * size).coerceAtMost(rows.length().toLong()).toInt()
            val end = minOf(start + size, rows.length())
            val tracks = (start until end).mapNotNull { index ->
                val item = rows.optJSONObject(index) ?: return@mapNotNull null
                val duration = item.optLong("duration")
                if (duration > 0) item.put("duration", duration / 1000L)
                parse(item)
            }
            if (start < end && tracks.isEmpty()) throw IOException("酷狗歌单缺少曲目标识")
            MusicPlaylistDetail(row, tracks, rows.length().toLong(), end < rows.length(), preservesRepeatedTracks = true)
        }
    }

    suspend fun charts(page: Int, size: Int): MusicPage<MusicRankingSummary> {
        require(page > 0 && size in 1..200)
        val data = read("https://mobilecdnbj.kugou.com/api/v5/rank/list?version=9108&plat=0&showtype=2&parentid=0&apiver=6&area_code=1&withsong=1".toHttpUrl())
        return kgCharts(data, page, size, source)
    }

    suspend fun tracks(kind: String, id: MusicResourceId, page: Int, size: Int): MusicPage<MusicTrack> {
        val data = read(kgCollectionUrl(kind, id, page, size, source))
        val rows = data.optJSONArray("info") ?: JSONArray()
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

internal fun kgCollectionUrl(
    kind: String,
    id: MusicResourceId,
    page: Int,
    size: Int,
    source: MusicSource = MusicSource.Kugou,
): HttpUrl {
    require(id.sourceId.builtIn == source && page > 0 && size in 1..200)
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

internal fun kgCharts(
    data: JSONObject,
    page: Int,
    size: Int,
    source: MusicSource = MusicSource.Kugou,
): MusicPage<MusicRankingSummary> {
    require(page > 0 && size in 1..200)
    val rows = data.optJSONArray("info") ?: JSONArray()
    val charts = (0 until rows.length()).mapNotNull { i ->
        val row = rows.optJSONObject(i) ?: return@mapNotNull null
        if (row.optInt("isvol", 1) != 1) return@mapNotNull null
        val id = row.optLong("rankid", 0).takeIf { it > 0 } ?: return@mapNotNull null
        val title = row.optString("rankname").trim().takeIf { it.isNotBlank() } ?: return@mapNotNull null
        MusicRankingSummary(MusicResourceId(source, id.toString()), title,
            row.optString("imgurl").replace("{size}", "480").takeIf { it.startsWith("https://") })
    }.distinctBy { it.id }
    val offset = ((page - 1L) * size).coerceAtMost(charts.size.toLong()).toInt()
    return MusicPage(charts.drop(offset).take(size), page, size, charts.size.toLong())
}

internal const val KG_PUBLIC = "lx-kg-special:"

internal fun kgPublicId(row: MusicPlaylistSummary, source: MusicSource = MusicSource.Kugou): Long {
    require(row.id.sourceId.builtIn == source && row.id.value.startsWith(KG_PUBLIC))
    require(row.privateLibraryScope == null && row.privateCollectionId == null &&
        row.playlistWriteScope == null && row.isEditable != true)
    val raw = row.id.value.removePrefix(KG_PUBLIC)
    return requireNotNull(raw.toLongOrNull()?.takeIf { it > 0 && it.toString() == raw })
}

internal fun kgSpecials(rows: JSONArray, source: MusicSource = MusicSource.Kugou): List<MusicPlaylistSummary> =
    (0 until rows.length()).mapNotNull { index ->
        val row = rows.optJSONObject(index) ?: return@mapNotNull null
        val id = row.optLong("specialid").takeIf { it > 0 } ?: return@mapNotNull null
        val name = row.optString("specialname").trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        MusicPlaylistSummary(MusicResourceId(source, KG_PUBLIC + id), name,
            artworkUrl = row.optString("imgurl").ifBlank { row.optString("img") }.replace("{size}", "480")
                .takeIf { it.startsWith("https://") || it.startsWith("http://") },
            creatorName = row.optString("nickname"), description = row.optString("intro"),
            trackCount = row.optInt("songcount", -1).takeIf { it >= 0 },
            playCount = row.optLong("playcount", row.optLong("play_count", -1L)).takeIf { it >= 0 },
            isEditable = false)
    }.distinctBy { it.id }

// Read the embedded data array only. Never evaluate page scripts.
internal fun kgSpecialRows(html: String): JSONArray {
    val marker = Regex("""global\.data\s*=\s*(?=\[)""").find(html)
        ?: throw IOException("酷狗公开歌单缺少曲目列表")
    return org.json.JSONTokener(html.substring(marker.range.last + 1)).nextValue() as? JSONArray
        ?: throw IOException("酷狗公开歌单格式错误")
}
