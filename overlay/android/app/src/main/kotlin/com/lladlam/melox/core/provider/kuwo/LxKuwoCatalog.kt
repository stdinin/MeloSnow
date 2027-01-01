package com.lladlam.melox.core.provider.kuwo

import com.lladlam.melox.core.music.model.*
import kotlinx.coroutines.async
import com.lladlam.melox.core.network.lxCatalogCall
import com.lladlam.melox.core.network.distinctLxCatalogEntries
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
    private val http = client.newBuilder().cookieJar(CookieJar.NO_COOKIES).followSslRedirects(false).callTimeout(12, TimeUnit.SECONDS).build()

    private suspend fun raw(url: HttpUrl): String =
        lxCatalogCall(http, Request.Builder().url(url).build()) {
            if (!it.isSuccessful) throw IOException("LX kw HTTP " + it.code)
            kwDecodePayload(it.body)
        }

    private suspend fun read(url: HttpUrl): JSONObject = try {
        JSONObject(raw(url))
    } catch (error: org.json.JSONException) {
        throw IOException("LX kw 目录响应格式异常", error)
    }

    suspend fun tags(): Map<String, Long> = kwTags(read(
        "https://wapi.kuwo.cn/api/pc/classify/playlist/getTagList?cmd=rcm_keyword_playlist&user=0&prod=kwplayer_pc_9.0.5.0&vipver=9.0.5.0&source=kwplayer_pc_9.0.5.0&loginUid=0&loginSid=0&appUid=76039576".toHttpUrl()
    ))

    suspend fun byTag(id: Long, page: Int): MusicPage<MusicPlaylistSummary> {
        require(id != 0L && id != Long.MIN_VALUE && page > 0)
        if (id < 0 && page > 1) return MusicPage(emptyList(), page, 30, hasMore = false)
        if (id > 0) {
            val data = read("https://wapi.kuwo.cn/api/pc/classify/playlist/getTagPlayList?loginUid=0&loginSid=0&appUid=76039576&pn=$page&rn=30&id=$id".toHttpUrl())
                .optJSONObject("data") ?: return MusicPage(emptyList(), page, 30, 0L, hasMore = false)
            val rows = data.optJSONArray("data") ?: org.json.JSONArray()
            return kwPlaylistPage(rows, page, 30, data.optLong("total", -1L))
        }
        val groups = try {
            org.json.JSONArray(raw("https://mobileinterfaces.kuwo.cn/er.s?type=get_pc_qz_data&f=web&prod=pc&id=${-id}".toHttpUrl()))
        } catch (error: org.json.JSONException) {
            throw IOException("LX kw 分类歌单响应格式异常", error)
        }
        val entries = org.json.JSONArray()
        for (i in 0 until groups.length()) {
            val group = groups.optJSONObject(i)?.optJSONArray("list") ?: continue
            for (j in 0 until group.length()) {
                val row = group.optJSONObject(j) ?: continue
                if (row.optString("type") in setOf("list", "songlist")) entries.put(row)
            }
        }
        return kwPlaylistPage(entries, page, 30, -1L).copy(hasMore = false)
    }

    suspend fun search(kind: String, query: String, page: Int, size: Int): JSONObject {
        require(kind in setOf("playlist", "album", "artist"))
        if (query.isBlank()) return JSONObject().put("TOTAL", 0).put("abslist", org.json.JSONArray())
        val url = kwWindow("https://search.kuwo.cn/r.s?rformat=json&encoding=utf8&ver=mbox&plat=pc", page, size)
            .addQueryParameter("all", query.trim()).addQueryParameter("ft", kind).build()
        return kwSearchResult { read(url) }
    }

    suspend fun chart(row: MusicRankingSummary, page: Int, size: Int): MusicPage<MusicTrack> {
        require(row.id.sourceId.builtIn == MusicSource.Kuwo)
        val url = kwWindow("https://kbangserver.kuwo.cn/ksong.s?from=pc&fmt=json&type=bang&data=content&isbang=1", page, size)
            .addQueryParameter("id", kwId(row.id.value)).build()
        return kwSongPage(read(url), page, size, parse)
    }

    suspend fun home(limit: Int, songs: Int = 0, ranks: Int = 0) = kotlinx.coroutines.coroutineScope {
        suspend fun <T> section(count: Int, block: suspend (Int) -> List<T>): Result<List<T>>? {
            if (count <= 0) return null
            return try {
                Result.success(block(count.coerceAtMost(200)).take(count))
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Result.failure(failure)
            }
        }
        val lists = async { section(limit) { playlists(1, it).items } }
        val latest = async { section(songs) { chart(kwBoards.first { it.id.value == "17" }, 1, it).items } }
        val results = listOfNotNull(lists.await(), latest.await())
        if (results.isNotEmpty() && results.all { it.isFailure } && ranks <= 0) throw results.first().exceptionOrNull()!!
        MusicHomeFeed(lists.await()?.getOrNull().orEmpty(), latest.await()?.getOrNull().orEmpty(),
            kwBoards.take(ranks.coerceAtLeast(0)))
    }

    suspend fun playlists(page: Int, size: Int): MusicPage<MusicPlaylistSummary> {
        require(page > 0 && size in 1..200)
        val url = "https://wapi.kuwo.cn/api/pc/classify/playlist/getRcmPlayList".toHttpUrl().newBuilder()
            .addQueryParameter("pn", page.toString()).addQueryParameter("rn", size.toString())
            .addQueryParameter("order", "hot").addQueryParameter("loginUid", "0").addQueryParameter("loginSid", "0")
        val data = read(url.build()).getJSONObject("data")
        return kwPlaylistPage(data.getJSONArray("data"), page, size, data.optLong("total", -1L))
    }

    suspend fun playlist(row: MusicPlaylistSummary, page: Int, size: Int): MusicPlaylistDetail {
        require(row.id.sourceId.builtIn == MusicSource.Kuwo && row.privateLibraryScope == null)
        require(row.id.value.startsWith(KW_PUBLIC) && row.privateCollectionId == null &&
            row.playlistWriteScope == null && row.isEditable != true)
        val pid = kwPlaylistId(row.id.value) { node ->
            val url = "https://qukudata.kuwo.cn/q.k?op=query&cont=ninfo&pn=0&rn=1&fmt=json&src=mbox&level=2"
                .toHttpUrl().newBuilder().addQueryParameter("node", node).build()
            read(url)
        }
        val body = read(kwWindow("https://nplserver.kuwo.cn/pl.svc?op=getlistinfo&encode=utf8&keyset=pl2012&identity=kuwo&pcmp4=1&newver=1", page, size)
            // Without the LX desktop version, Kuwo can report a positive total and omit public rows.
            .addQueryParameter("vipver", "MUSIC_9.0.5.0_W1")
            .addQueryParameter("pid", pid).build())
        val tracks = kwTracks(body).mapNotNull(parse)
        val total = body.optLong("total", -1L).takeIf { it >= 0L }
        return MusicPlaylistDetail(row, tracks, total, tracks.isNotEmpty() &&
            (total?.let { page.toLong() * size < it } ?: (tracks.size >= size)), preservesRepeatedTracks = true)
    }

    suspend fun artist(row: MusicArtistSummary, page: Int, size: Int): MusicArtistDetail {
        require(row.id.sourceId.builtIn == MusicSource.Kuwo)
        val body = read(kwWindow("https://search.kuwo.cn/r.s?stype=artist2music&sortby=0&encoding=utf8&rformat=json", page, size)
            .addQueryParameter("artistid", kwId(row.id.value)).build())
        val result = kwSongPage(body, page, size, parse)
        return MusicArtistDetail(row, result.items, result.total, result.hasMore)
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

internal fun kwSongPage(body: JSONObject, page: Int, size: Int, parse: (JSONObject) -> MusicTrack?): MusicPage<MusicTrack> {
    // A response may omit musiclist entirely (an empty last page); that is an empty page, not a format error.
    val count = kwMusiclist(body).length()
    val tracks = kwTracks(body).mapNotNull(parse)
    if (count > 0 && tracks.isEmpty()) throw IOException("酷我曲目数据缺少标识")
    val total = listOf("total", "songnum", "num").firstNotNullOfOrNull { body.optLong(it, -1L).takeIf { n -> n >= 0 } }
    return MusicPage(tracks, page, size, total, count > 0 &&
        (total?.let { page.toLong() * size < it } ?: (count >= size)))
}

private fun kwMusiclist(body: JSONObject): org.json.JSONArray = body.optJSONArray("musiclist") ?: org.json.JSONArray()

internal fun kwTracks(body: JSONObject, album: MusicAlbumSummary? = null): List<JSONObject> = buildList {
    val rows = kwMusiclist(body)
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: continue
        val id = row.optString("id").removePrefix("MUSIC_").toLongOrNull()?.takeIf { it > 0L } ?: continue
        add(JSONObject().put("MUSICRID", "MUSIC_$id").put("SONGNAME", row.optString("name"))
            .put("isrc", com.lladlam.melox.core.music.model.lxRecordingCode(row))
            .put("ARTISTID", row.optString("artistid"))
            .put("ARTIST", row.optString("artist")).put("DURATION", row.optString("duration").ifBlank { row.optString("song_duration") })
            .put("ALBUM", album?.title ?: row.optString("album"))
            .put("ALBUMID", album?.id?.value ?: row.optString("albumid"))
            .put("FORMATS", row.optString("formats")).put("N_MINFO", row.optString("N_MINFO")))
    }
}

internal const val KW_PUBLIC = "lx-kw-playlist:"

private const val KW_NODE = "node:"

internal suspend fun kwPlaylistId(raw: String, resolve: suspend (String) -> JSONObject): String {
    require(raw.startsWith(KW_PUBLIC))
    val value = raw.removePrefix(KW_PUBLIC)
    if (!value.startsWith(KW_NODE)) return kwId(value)
    val result = resolve(kwId(value.removePrefix(KW_NODE)))
    return kwId(result.getJSONArray("child").getJSONObject(0).optString("sourceid"))
}

internal fun kwPlaylistPage(rows: org.json.JSONArray, page: Int, size: Int, count: Long): MusicPage<MusicPlaylistSummary> {
    val total = count.takeIf { it >= 0L }
    val items = buildList {
        for (i in 0 until rows.length()) {
            val item = rows.optJSONObject(i) ?: continue
            val digest = item.optInt("digest", 8)
            if (digest !in setOf(5, 8)) continue
            val id = item.optLong("playlistid", item.optLong("id", -1L)).takeIf { it > 0 } ?: continue
            // Search and tag rows arrive HTML-escaped; a bare "&nbsp;" is an empty title.
            val name = kwDecodeText(item.optString("name")).takeIf { it.isNotEmpty() } ?: continue
            val image = item.optString("img").ifBlank { item.optString("pic") }
            add(MusicPlaylistSummary(
                id = MusicResourceId(MusicSource.Kuwo, KW_PUBLIC + (if (digest == 5) KW_NODE else "") + id),
                title = name,
                artworkUrl = image.takeIf { it.startsWith("https://") || it.startsWith("http://") },
                creatorName = kwText(item, "uname", "nickname").takeIf(String::isNotEmpty),
                description = kwText(item, "desc", "intro").takeIf(String::isNotEmpty),
                trackCount = item.optInt("total", item.optInt("songnum", -1)).takeIf { it >= 0 },
                playCount = item.optLong("listencnt", item.optLong("playcnt", -1L)).takeIf { it >= 0 },
                isEditable = false,
            ))
        }
    }
    return MusicPage(items.distinctLxCatalogEntries(), page, size, total, rows.length() > 0 &&
        (total?.let { page.toLong() * size < it } ?: (rows.length() >= size)))
}

// Kuwo catalog text is HTML-escaped even though it travels inside JSON.
private val kwHtmlEntity = Regex("&(#[xX][0-9a-fA-F]{1,6}|#[0-9]{1,7}|[a-zA-Z]{2,8});")
private val kwNamedEntities = mapOf(
    "nbsp" to " ", "amp" to "&", "quot" to "\"", "apos" to "'", "lt" to "<", "gt" to ">",
    "middot" to "·", "mdash" to "—", "ndash" to "–", "hellip" to "…", "copy" to "©",
    "lsquo" to "‘", "rsquo" to "’", "ldquo" to "“", "rdquo" to "”",
)
private val kwExtraSpaces = Regex(" {2,}")

/** Decode common entities, turn non-breaking spaces into plain ones and collapse repeated spaces. */
internal fun kwDecodeText(raw: String): String {
    val decoded = kwHtmlEntity.replace(raw) { match ->
        val entity = match.groupValues[1]
        when {
            entity.startsWith("#x", ignoreCase = true) -> entity.drop(2).toIntOrNull(16)?.let(::kwCodePoint) ?: match.value
            entity.startsWith("#") -> entity.drop(1).toIntOrNull()?.let(::kwCodePoint) ?: match.value
            else -> kwNamedEntities[entity.lowercase()] ?: match.value
        }
    }
    return kwExtraSpaces.replace(decoded.replace('\u00a0', ' ').replace('\u202f', ' '), " ").trim()
}

private fun kwCodePoint(code: Int): String? =
    code.takeIf { it in 1..0x10FFFF && it !in 0xD800..0xDFFF }?.let { String(Character.toChars(it)) }

/** First decoded alias that still has content; a bare "&nbsp;" does not shadow the next alias. */
private fun kwText(item: JSONObject, vararg keys: String): String =
    keys.asSequence().map { kwDecodeText(item.optString(it)) }.firstOrNull(String::isNotEmpty).orEmpty()

internal fun <T : Any> kwResults(data: JSONObject, page: Int, size: Int, parse: (JSONObject) -> T?): MusicPage<T> {
    val rows = kwSearchRows(data)
    val items = (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.let(parse) }
    val total = data.optLong("TOTAL", -1L).takeIf { it >= 0L }
    return MusicPage(items.distinctLxCatalogEntries(), page, size, total, rows.length() > 0 &&
        (total?.let { page.toLong() * size < it } ?: (rows.length() >= size)))
}

internal fun kwAlbumRow(row: JSONObject): MusicAlbumSummary? {
    val id = row.optLong("albumid", row.optLong("ALBUMID", row.optLong("id"))).takeIf { it > 0 } ?: return null
    val title = kwText(row, "name", "album", "ALBUM")
    if (title.isEmpty()) return null
    return MusicAlbumSummary(MusicResourceId(MusicSource.Kuwo, id.toString()), title,
        artworkUrl = row.optString("pic").takeIf { it.startsWith("https://") },
        trackCount = row.optLong("songnum", -1L).takeIf { it >= 0 })
}

internal fun kwArtistRow(row: JSONObject): MusicArtistSummary? {
    val id = row.optLong("artistid", row.optLong("ARTISTID", row.optLong("id"))).takeIf { it > 0 } ?: return null
    val name = kwText(row, "name", "ARTIST", "NAME").takeIf(String::isNotEmpty) ?: return null
    return MusicArtistSummary(MusicResourceId(MusicSource.Kuwo, id.toString()), name)
}

// Public board IDs from LX kw. Only the directory is fixed, entries are read per page.
private val kwBoards = listOf(
    "93" to "飙升榜", "17" to "新歌榜", "16" to "热歌榜", "104" to "华语榜",
    "182" to "粤语榜", "22" to "欧美榜", "184" to "韩语榜", "183" to "日语榜",
    "26" to "经典怀旧榜", "204" to "现场音乐榜", "242" to "电音榜", "278" to "古风音乐榜",
    "64" to "影视金曲榜", "290" to "ACG新歌榜", "255" to "KTV点唱榜", "187" to "流行趋势榜",
).map { (id, name) -> MusicRankingSummary(MusicResourceId(MusicSource.Kuwo, id), name) }

internal fun kwCharts(page: Int, size: Int): MusicPage<MusicRankingSummary> {
    require(page > 0 && size in 1..200)
    val start = ((page - 1L) * size).coerceAtMost(kwBoards.size.toLong()).toInt()
    return MusicPage(kwBoards.drop(start).take(size), page, size, kwBoards.size.toLong())
}

// The selector has one Long key. Negative keys distinguish digest 43 from 10000.
internal fun kwTags(body: JSONObject): Map<String, Long> = buildMap {
    val groups = body.optJSONArray("data") ?: return@buildMap
    for (i in 0 until groups.length()) {
        val rows = groups.optJSONObject(i)?.optJSONArray("data") ?: continue
        for (j in 0 until rows.length()) {
            val row = rows.optJSONObject(j) ?: continue
            val id = row.optLong("id", 0L).takeIf { it > 0L } ?: continue
            val name = row.optString("name").trim()
            if (name.isBlank() || name == "排行榜" || name == "推荐歌单" || name in this) continue
            when (row.optInt("digest")) {
                10000 -> put(name, id)
                43 -> put(name, -id)
            }
        }
    }
}
