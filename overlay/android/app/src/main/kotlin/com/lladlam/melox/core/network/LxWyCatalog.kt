package com.lladlam.melox.core.network

import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

/** Ignore JSON null without confusing it with a literal song or artist name. */
internal fun JSONObject.lxNeteaseText(key: String): String? =
    (opt(key) as? String)?.trim()?.takeIf(String::isNotEmpty)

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
            .getJSONObject("data")
        return hotWords(data.getJSONArray("itemList"), "searchWord")
    }

    fun playlists(category: String, page: Int, size: Int): JSONArray {
        val args = window(page, size)
        val cat = category.trim().ifBlank { "全部" }
        val response = when (cat) {
            "排行榜" -> read("/api/toplist", JSONObject())
            "推荐歌单" -> read("/api/personalized/playlist", args)
            "精品歌单" -> read("/api/playlist/highquality/list", args.put("cat", "全部").put("lasttime", 0))
            else -> read("/api/playlist/list", args.put("cat", cat).put("order", "hot"))
        }
        return response.getJSONArray(when (cat) {
            "排行榜" -> "list"
            "推荐歌单" -> "result"
            else -> "playlists"
        })
    }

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

    fun artist(id: Long, page: Int, size: Int): JSONArray {
        require(id > 0)
        return read("/api/v2/artist/songs", window(page, size).put("id", id)).getJSONArray("songs")
    }

    fun lyric(id: Long): JSONObject {
        require(id > 0)
        val args = JSONObject().put("id", id).put("cp", false)
        for (key in listOf("lv", "tv", "rv", "kv", "yv", "ytv", "yrv")) args.put(key, 0)
        return read("/api/song/lyric/v1", args)
    }
}
