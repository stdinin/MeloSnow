package com.lladlam.melox.core.network

import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

/** Ignore JSON null without confusing it with a literal song or artist name. */
internal fun JSONObject.lxNeteaseText(key: String): String? =
    (opt(key) as? String)?.trim()?.takeIf(String::isNotEmpty)

internal data class LxWyPlaylistPage(
    val items: JSONArray,
    val total: Long? = null,
    val hasMore: Boolean = false,
)

internal data class LxWyArtistPage(
    val songs: JSONArray,
    val total: Long? = null,
    val more: Boolean? = null,
)

/**
 * LX wy public-catalog adapter. Only the transport is supplied by the host.
 * No account, playback endpoint or third-party script sees these requests.
 * Call from Dispatchers.IO. Pages are one-based at the provider boundary.
 */
internal class LxWyCatalog(private val request: (String, JSONObject) -> JSONObject) {
    private fun read(path: String, args: JSONObject): JSONObject {
        val body = request(path, args)
        if (body.optInt("code", 200) != 200) throw IOException("LX wy 请求失败 " + body.optInt("code"))
        return body
    }

    private fun window(page: Int, size: Int): JSONObject {
        require(page > 0 && size in 1..200)
        return JSONObject().put("offset", (page - 1L) * size).put("limit", size).put("total", page == 1)
    }

    fun search(keyword: String, type: Int, page: Int, size: Int): JSONObject {
        require(type in setOf(1, 10, 100, 1000))
        val term = keyword.trim()
        require(term.isNotEmpty())
        val args = window(page, size).put("s", term).put("type", type)
        // LX Desktop also documents cloudsearch. The old song/list/page endpoint
        // is retired on some deployments. Accept both result formats.
        val body = read("/api/cloudsearch/pc", args)
        body.optJSONObject("result")?.let { result ->
            if (result.isNull("privileges")) body.optJSONArray("privileges")?.let { result.put("privileges", it) }
            return result
        }
        if (type != 1) throw IOException("LX wy 搜索缺少 result")
        val data = body.optJSONObject("data") ?: throw IOException("LX wy 搜索缺少 data")
        val resources = data.optJSONArray("resources") ?: throw IOException("LX wy 缺少 resources")
        val songs = JSONArray()
        for (i in 0 until resources.length()) {
            val item = resources.optJSONObject(i)?.optJSONObject("baseInfo")?.optJSONObject("simpleSongData")
            if (item != null) songs.put(item)
        }
        return JSONObject().put("songs", songs).apply {
            data.optLong("totalCount", -1L).takeIf { it >= 0L }?.let { put("songCount", it) }
            if (!data.isNull("hasMore")) put("hasMore", data.optBoolean("hasMore"))
            data.optJSONArray("privileges")?.let { put("privileges", it) }
        }
    }

    fun hotSearch(): List<String> {
        val data = read("/api/search/chart/detail", JSONObject().put("id", "HOT_SEARCH_SONG#@#"))
            .optJSONObject("data") ?: return emptyList()
        val list = data.optJSONArray("itemList") ?: return emptyList()
        return hotWords(list, "searchWord")
    }

    fun playlistsPage(category: String, page: Int, size: Int): LxWyPlaylistPage {
        val args = window(page, size)
        val cat = category.trim().ifBlank { "全部" }
        val singlePage = cat == "排行榜" || cat == "推荐歌单" || cat == "精品歌单"
        if (singlePage && page > 1) return LxWyPlaylistPage(JSONArray(), total = null, hasMore = false)
        val response = when (cat) {
            "排行榜" -> read("/api/toplist", JSONObject())
            "推荐歌单" -> read("/api/personalized/playlist", args)
            "精品歌单" -> read("/api/playlist/highquality/list", args.put("cat", "全部").put("lasttime", 0))
            else -> read("/api/playlist/list", args.put("cat", cat).put("order", "hot"))
        }
        val key = when (cat) {
            "排行榜" -> "list"
            "推荐歌单" -> "result"
            else -> "playlists"
        }
        val items = response.optJSONArray(key) ?: JSONArray()
        if (singlePage) {
            return LxWyPlaylistPage(items, total = items.length().toLong(), hasMore = false)
        }
        val total = response.optLong("total", -1L).takeIf { it >= 0L }
        val more = if (response.has("more")) {
            response.optBoolean("more", false)
        } else {
            total?.let { page.toLong() * size < it } ?: (items.length() >= size)
        }
        return LxWyPlaylistPage(items, total = total, hasMore = items.length() > 0 && more)
    }

    fun playlists(category: String, page: Int, size: Int): JSONArray =
        playlistsPage(category, page, size).items

    fun playlist(id: Long): JSONObject {
        require(id > 0)
        val result = read("/api/v3/playlist/detail", JSONObject().put("id", id).put("n", 1000).put("s", 0))
        val list = result.getJSONObject("playlist")
        if (list.getLong("id") != id) throw IOException("LX wy 歌单 ID 不匹配")
        return list
    }

    fun album(id: Long): JSONArray {
        require(id > 0)
        return read("/api/v1/album/$id", JSONObject()).getJSONArray("songs")
    }

    /**
     * /api/v2/artist/songs returned unrelated artists on the live service. The v1
     * route is the anonymous request the library client already relies on and also
     * reports `total`/`more`, which later pages need to paginate correctly.
     */
    fun artistPage(id: Long, page: Int, size: Int): LxWyArtistPage {
        require(id > 0)
        val args = window(page, size).put("id", id).put("order", "hot").put("total", true)
        val body = read("/api/v1/artist/songs", args)
        val total = body.optLong("total", -1L).takeIf { it >= 0L }
        val more = if (body.isNull("more")) null else body.optBoolean("more", false)
        return LxWyArtistPage(body.optJSONArray("songs") ?: JSONArray(), total = total, more = more)
    }

    /** Rows only; kept for callers that ignore pagination. Prefer [artistPage]. */
    fun artist(id: Long, page: Int, size: Int): JSONArray = artistPage(id, page, size).songs

    fun lyric(id: Long): JSONObject {
        require(id > 0)
        val args = JSONObject().put("id", id).put("cp", false)
        for (key in listOf("lv", "tv", "rv", "kv", "yv", "ytv", "yrv")) args.put(key, 0)
        return read("/api/song/lyric/v1", args)
    }
}
