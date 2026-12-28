package com.lladlam.melox.core.provider.qqmusic

import com.lladlam.melox.core.music.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import com.lladlam.melox.core.network.lxCatalogCall
import com.lladlam.melox.core.network.distinctLxCatalogEntries
import com.lladlam.melox.core.network.readBoundedBytes
import com.lladlam.melox.core.network.LX_SONG_RESPONSE_LIMIT
import okhttp3.CookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Public QQ catalog only. Never use the account client or its credential refresh interceptor here. */
internal class LxQqCatalog(
    private val parseTrack: (JSONObject) -> MusicTrack?,
    private val send: suspend (JSONObject) -> JSONObject,
) {
    private suspend fun request(module: String, method: String, params: JSONObject, ct: Int = 24, cv: Int = 4747474): JSONObject {
        val comm = JSONObject().put("uin", 0).put("ct", ct).put("cv", cv).put("format", "json")
            .put("inCharset", "utf-8").put("outCharset", "utf-8")
        val req = JSONObject().put("module", module).put("method", method).put("param", params)
        val root = send(JSONObject().put("comm", comm).put("req_0", req))
        val result = root.optJSONObject("req_0")
        if (root.optInt("code", 0) != 0 || result == null || result.optInt("code", 0) != 0) {
            throw IOException("QQ 音乐公开目录请求失败 ($method)")
        }
        return result.optJSONObject("data") ?: throw IOException("QQ 音乐目录缺少数据 ($method)")
    }

    private fun songs(data: JSONObject, page: Int, size: Int, key: String = "songList"): MusicPage<MusicTrack> {
        val list = data.optJSONArray(key) ?: throw IOException("QQ 音乐目录缺少歌曲列表")
        val rows = buildList {
            for (i in 0 until list.length()) {
                val row = list.optJSONObject(i) ?: continue
                val song = row.optJSONObject("songInfo") ?: row.optJSONObject("trackInfo")
                    ?: row.optJSONObject("track_info") ?: row.optJSONObject("song") ?: row
                parseTrack(song)?.let { add(it) }
            }
        }
        val total = listOf("totalNum", "total_num", "total", "total_song_num")
            .firstNotNullOfOrNull { data.optLong(it, -1L).takeIf { n -> n >= 0 } }
        return MusicPage(rows, page, size, total, list.length() > 0 &&
            (total?.let { page.toLong() * size < it } ?: (list.length() >= size)))
    }

    suspend fun album(album: MusicAlbumSummary, page: Int, size: Int) = withContext(Dispatchers.IO) {
        val id = album.id.value
        require(album.id.source == MusicSource.QQMusic && id.isNotBlank())
        val index = page.coerceAtLeast(1)
        val limit = size.coerceIn(1, 200)
        val params = JSONObject().put("begin", (index - 1L) * limit).put("num", limit)
        val numeric = id.toLongOrNull()
        if (numeric == null) params.put("albumMid", id) else params.put("albumId", numeric)
        val data = request("music.musichallAlbum.AlbumSongList", "GetAlbumSongList", params)
        val result = songs(data, index, limit)
        MusicAlbumDetail(album, result.items, result.total, result.hasMore)
    }

    suspend fun artist(artist: MusicArtistSummary, page: Int, size: Int) = withContext(Dispatchers.IO) {
        require(artist.id.source == MusicSource.QQMusic)
        val index = page.coerceAtLeast(1)
        val limit = size.coerceIn(1, 200)
        val params = JSONObject().put("singerMid", artist.id.value).put("order", 1)
            .put("begin", (index - 1L) * limit).put("num", limit)
        val data = request("musichall.song_list_server", "GetSingerSongList", params)
        val result = songs(data, index, limit)
        MusicArtistDetail(artist, result.items, result.total, result.hasMore)
    }

    suspend fun playlists(page: Int, size: Int) = withContext(Dispatchers.IO) {
        val index = page.coerceAtLeast(1)
        val limit = size.coerceIn(1, 30)
        val feed = JSONObject().put("From", (index - 1L) * limit).put("Size", limit)
        val params = JSONObject().put("IsReqFeed", true).put("FeedReq", feed)
        val data = request("music.playlist.PlaylistSquare", "GetRecommendWhole", params, 20, 1602)
            .optJSONObject("FeedRsp") ?: throw IOException("QQ 音乐推荐歌单缺少 FeedRsp")
        val list = data.optJSONArray("List") ?: org.json.JSONArray()
        playlistPage(list, index, limit, data.optLong("FromLimit", -1L).takeIf { it > 0 })
    }

    suspend fun categories(): Map<String, Long> = withContext(Dispatchers.IO) {
        val groups = request("playlist.PlaylistAllCategoriesServer", "get_all_categories",
            JSONObject().put("qq", ""), 20, 1602).optJSONArray("v_group") ?: return@withContext emptyMap()
        val tags = linkedMapOf<String, Long>()
        for (i in 0 until groups.length()) {
            val items = groups.optJSONObject(i)?.optJSONArray("v_item") ?: continue
            for (j in 0 until items.length()) {
                val tag = items.optJSONObject(j) ?: continue
                val name = tag.optString("name").trim()
                val id = tag.optLong("id", -1L)
                if (id > 0 && name.isNotEmpty() && name !in tags && name != "推荐歌单" && name != "排行榜") {
                    tags[name] = id
                }
            }
        }
        tags
    }

    suspend fun category(id: Long, page: Int, size: Int) = withContext(Dispatchers.IO) {
        require(id > 0 && page > 0 && size in 1..50)
        val params = JSONObject().put("titleid", id).put("category_id", id).put("caller", "0")
            .put("size", size).put("page", page - 1).put("use_page", 1)
        val data = request("playlist.PlayListCategoryServer", "get_category_content", params, 20, 1602)
            .optJSONObject("content") ?: return@withContext MusicPage(emptyList(), page, size, 0L, hasMore = false)
        val items = data.optJSONArray("v_item") ?: org.json.JSONArray()
        playlistPage(items, page, size, data.optLong("total_cnt", -1L).takeIf { it >= 0 })
    }

    private fun playlistPage(list: org.json.JSONArray, index: Int, limit: Int, total: Long?): MusicPage<MusicPlaylistSummary> {
        val rows = buildList {
            for (i in 0 until list.length()) {
                val item = list.optJSONObject(i) ?: continue
                val basic = (item.optJSONObject("Playlist") ?: item).optJSONObject("basic") ?: continue
                val tid = basic.optLong("tid", -1L).takeIf { it > 0 } ?: continue
                val cover = basic.optJSONObject("cover")
                add(MusicPlaylistSummary(
                    id = MusicResourceId(MusicSource.QQMusic, TX_PUBLIC + tid),
                    title = basic.optString("title").ifBlank { "QQ 音乐歌单" },
                    artworkUrl = cover?.optString("medium_url")?.ifBlank { cover.optString("default_url") }
                        ?.takeIf { it.isNotBlank() }?.replaceFirst("http://", "https://"),
                    creatorName = basic.optJSONObject("creator")?.optString("nick"),
                    description = basic.optString("desc").replace("<br>", "\n"),
                    trackCount = basic.optInt("song_cnt", -1).takeIf { it >= 0 },
                    playCount = basic.optLong("play_cnt", -1L).takeIf { it >= 0 },
                    isEditable = false,
                ))
            }
        }
        return MusicPage(rows.distinctLxCatalogEntries(), index, limit, total, list.length() > 0 &&
            (total?.let { index.toLong() * limit < it } ?: (list.length() == limit)))
    }

    suspend fun playlist(row: MusicPlaylistSummary, page: Int, size: Int) = withContext(Dispatchers.IO) {
        require(row.id.sourceId.builtIn == MusicSource.QQMusic && row.id.value.startsWith(TX_PUBLIC))
        require(row.privateLibraryScope == null && row.privateCollectionId == null &&
            row.playlistWriteScope == null && row.isEditable != true)
        val raw = row.id.value.removePrefix(TX_PUBLIC)
        val tid = requireNotNull(raw.toLongOrNull()?.takeIf { it > 0 && it.toString() == raw })
        val index = page.coerceAtLeast(1)
        val limit = size.coerceIn(1, 200)
        val params = JSONObject().put("disstid", tid).put("song_begin", (index - 1L) * limit)
            .put("song_num", limit).put("orderlist", 1).put("onlysonglist", 0)
            .put("userinfo", 1).put("tag", 1).put("enc_host_uin", "")
        val data = request("music.srfDissInfo.aiDissInfo", "uniform_get_Dissinfo", params)
        val info = data.optJSONObject("dirinfo")
        if (info != null && info.optLong("disstid", tid) != tid) throw IOException("QQ 音乐歌单已变化")
        val result = songs(data, index, limit, "songlist")
        MusicPlaylistDetail(row, result.items, result.total, result.hasMore, preservesRepeatedTracks = true)
    }

    suspend fun <T : Any> search(query: String, page: Int, size: Int, type: Int, parse: (JSONObject) -> T?) =
        withContext(Dispatchers.IO) {
            val keys = when (type) {
                1 -> listOf("singer", "item_singer")
                2 -> listOf("album", "item_album")
                3 -> listOf("songlist", "item_songlist", "playlist")
                else -> throw IllegalArgumentException("Unsupported QQ catalog search")
            }
            val index = page.coerceAtLeast(1)
            val limit = size.coerceIn(1, 50)
            if (query.isBlank()) return@withContext MusicPage<T>(emptyList(), index, limit, 0L)
            val params = JSONObject().put("query", query.trim()).put("search_type", type)
                .put("num_per_page", limit).put("page_num", index).put("highlight", 0)
                .put("remoteplace", "txt.newclient.top")
                .put("searchid", java.util.UUID.randomUUID().toString().replace("-", "").uppercase() + (10000..99999).random())
            val data = request("music.search.SearchCgiService", "DoSearchForQQMusicDesktop", params, 11, 0)
            val body = data.getJSONObject("body")
            val list = keys.firstNotNullOfOrNull { body.optJSONArray(it) ?: body.optJSONObject(it)?.optJSONArray("list") }
                ?: throw IOException("QQ 音乐分类搜索缺少结果列表")
            val rows = (0 until list.length()).mapNotNull { list.optJSONObject(it)?.let(parse) }
            val total = data.optJSONObject("meta")?.optLong("sum", -1L)?.takeIf { it >= 0 }
            MusicPage(rows.distinctLxCatalogEntries(), index, limit, total, list.length() > 0 &&
                (total?.let { index.toLong() * limit < it } ?: (list.length() == limit)))
        }

    suspend fun charts(page: Int, size: Int, parse: (JSONObject, Int) -> List<MusicRankingSummary>) =
        withContext(Dispatchers.IO) {
            val data = request("music.musicToplist.Toplist", "GetAll", JSONObject())
            if (!data.has("group")) throw IOException("QQ 音乐缺少榜单分组")
            val all = parse(data, Int.MAX_VALUE).distinctBy { it.id }
            val index = page.coerceAtLeast(1)
            val limit = size.coerceIn(1, 200)
            val from = ((index - 1L) * limit).coerceAtMost(all.size.toLong()).toInt()
            MusicPage(all.drop(from).take(limit), index, limit, all.size.toLong())
        }

    suspend fun chart(row: MusicRankingSummary, page: Int, size: Int) = withContext(Dispatchers.IO) {
        require(row.id.sourceId.builtIn == MusicSource.QQMusic)
        val top = requireNotNull(row.id.value.toLongOrNull()?.takeIf { it > 0 })
        val index = page.coerceAtLeast(1)
        val limit = size.coerceIn(1, 200)
        val params = JSONObject().put("topId", top).put("offset", (index - 1L) * limit)
            .put("num", limit).put("withTags", true)
        val data = request("music.musicToplist.Toplist", "GetDetail", params)
        val key = listOf("songInfoList", "song", "songlist", "songs").firstOrNull { data.optJSONArray(it) != null }
            ?: throw IOException("QQ 音乐榜单缺少曲目")
        val detail = data.optJSONObject("data")
        val info = detail?.optJSONObject("info") ?: data.optJSONObject("info") ?: detail
        val total = info?.optLong("totalNum", -1L)?.takeIf { it >= 0 }
        if (total != null) data.put("totalNum", total)
        songs(data, index, limit, key)
    }

    suspend fun home(playlistLimit: Int, songLimit: Int, chartLimit: Int,
        parseCharts: (JSONObject, Int) -> List<MusicRankingSummary>) = kotlinx.coroutines.coroutineScope {
        val lists = async { section(playlistLimit) { playlists(1, it).items } }
        val tracks = async { section(songLimit) { limit ->
            withContext(Dispatchers.IO) {
                val data = request("newsong.NewSongServer", "get_new_song_info", JSONObject().put("type", 5))
                songs(data, 1, limit, if (data.has("songlist")) "songlist" else "songs").items.take(limit)
            }
        } }
        val tops = async { section(chartLimit) { charts(1, it, parseCharts).items } }
        val results = listOfNotNull(lists.await(), tracks.await(), tops.await())
        if (results.isNotEmpty() && results.all { it.isFailure }) throw results.first().exceptionOrNull()!!
        MusicHomeFeed(lists.await()?.getOrNull().orEmpty(), tracks.await()?.getOrNull().orEmpty(),
            tops.await()?.getOrNull().orEmpty())
    }

    private suspend fun <T> section(limit: Int, load: suspend (Int) -> List<T>): Result<List<T>>? {
        if (limit <= 0) return null
        return try {
            Result.success(load(limit))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}

internal fun qqGuestClient(client: OkHttpClient) = client.newBuilder()
    .cookieJar(CookieJar.NO_COOKIES).followSslRedirects(false).callTimeout(12, TimeUnit.SECONDS).build()

internal fun qqPublicTransport(client: OkHttpClient): suspend (JSONObject) -> JSONObject {
    val http = qqGuestClient(client)
    return { payload ->
        val request = Request.Builder().url("https://u.y.qq.com/cgi-bin/musicu.fcg")
            .header("Referer", "https://y.qq.com/")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        lxCatalogCall(http, request) {
            if (!it.isSuccessful) throw IOException("QQ 音乐目录 HTTP ${it.code}")
            try {
                JSONObject(it.body.byteStream().readBoundedBytes(LX_SONG_RESPONSE_LIMIT).toString(Charsets.UTF_8))
            } catch (error: org.json.JSONException) {
                throw IOException("QQ 音乐目录响应格式异常", error)
            }
        }
    }
}

internal const val TX_PUBLIC = "lx-tx-public:"
