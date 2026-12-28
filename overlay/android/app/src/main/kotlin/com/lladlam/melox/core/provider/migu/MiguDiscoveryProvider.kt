package com.lladlam.melox.core.provider.migu

import com.lladlam.melox.core.music.model.MusicHomeFeed
import com.lladlam.melox.core.music.model.MusicPage
import com.lladlam.melox.core.music.model.MusicPlaylistDetail
import com.lladlam.melox.core.music.model.MusicPlaylistSummary
import com.lladlam.melox.core.music.model.MusicRankingSummary
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.provider.HomeFeedCapability
import com.lladlam.melox.core.music.provider.MusicCapability
import com.lladlam.melox.core.music.provider.MusicProvider
import com.lladlam.melox.core.music.provider.PlaylistCatalogCapability
import com.lladlam.melox.core.music.provider.PagedPlaylistDiscovery
import com.lladlam.melox.core.music.provider.RankingCatalogCapability
import com.lladlam.melox.core.network.LX_SONG_RESPONSE_LIMIT
import com.lladlam.melox.core.network.LxMiguCatalog
import com.lladlam.melox.core.network.lxCatalogCall
import com.lladlam.melox.core.network.readBoundedBytes
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

// Public endpoints and response shapes adapted from LX Mobile c7ea485 and
// LX Desktop 84b4638, musicSdk/mg/{songList,leaderboard,musicInfo}.js (Apache-2.0).
internal class MiguDiscoveryProvider(
    private val http: OkHttpClient = OkHttpClient.Builder().cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false).followSslRedirects(false).callTimeout(10, TimeUnit.SECONDS).build(),
) : MusicProvider, HomeFeedCapability, PlaylistCatalogCapability, PagedPlaylistDiscovery, RankingCatalogCapability {
    override val sourceId = LxMiguCatalog.source
    override val displayName = "咪咕音乐"
    override val capabilities = setOf(MusicCapability.HomeRecommendations, MusicCapability.Playlists, MusicCapability.Rankings)

    override suspend fun homeFeed(playlistLimit: Int, newSongLimit: Int, rankingLimit: Int): MusicHomeFeed =
        MusicHomeFeed(
            recommendedPlaylists = if (playlistLimit > 0) playlists(1, playlistLimit).items.take(playlistLimit) else emptyList(),
            rankings = chartCatalog.take(rankingLimit),
        )

    // The active upstream directory is a fixed list. Only the song lists use the network.
    internal val chartCatalog = listOf(
        "27553319" to "新歌榜",
        "27186466" to "热歌榜",
        "27553408" to "原创榜",
        "75959118" to "音乐风向榜",
        "76557036" to "彩铃分贝榜",
        "76557745" to "会员臻爱榜",
        "23189800" to "港台榜",
        "23189399" to "内地榜",
        "19190036" to "欧美榜",
        "83176390" to "国风金曲榜",
    ).map { (id, name) -> MusicRankingSummary(MusicResourceId(sourceId, id), name) }

    override suspend fun rankings(page: Int, pageSize: Int): MusicPage<MusicRankingSummary> {
        require(page > 0 && pageSize > 0)
        val from = ((page.toLong() - 1) * pageSize).coerceAtMost(chartCatalog.size.toLong()).toInt()
        return MusicPage(chartCatalog.drop(from).take(pageSize), page, pageSize, chartCatalog.size.toLong())
    }

    override suspend fun rankingTracks(ranking: MusicRankingSummary, page: Int, pageSize: Int): MusicPage<MusicTrack> {
        require(page > 0 && pageSize > 0 && chartCatalog.any { it.id == ranking.id })
        if (page > 1) return MusicPage(emptyList(), page, pageSize, hasMore = false)
        val rows = read(
            "MIGUM2.0/v1.0/content/querycontentbyId.do",
            "columnId" to ranking.id.value, "needAll" to "0",
        ).optJSONObject("columnInfo")?.optJSONArray("contents") ?: JSONArray()
        val tracks = JSONArray()
        for (row in rows.objects()) {
            row.optJSONObject("objectInfo")?.let { tracks.put(chartSong(it)) }
        }
        // The upstream request has no offset and returns the complete chart.
        val items = parseTracks(tracks, page, pageSize)
        return MusicPage(items, page, pageSize, items.size.toLong(), hasMore = false)
    }

    private fun chartSong(row: JSONObject): JSONObject {
        val formats = JSONArray()
        for (format in row.optJSONArray("newRateFormats").objects()) {
            formats.put(JSONObject().put("formatType", format.optString("formatType"))
                .put("asize", format.optLong("size")).put("isize", format.optLong("androidSize")))
        }
        val normalized = JSONObject()
        for (field in listOf("songId", "copyrightId", "album", "albumId", "lrcUrl", "mrcUrl", "trcUrl", "isrc", "ISRC")) {
            normalized.put(field, row.opt(field))
        }
        return normalized
            .put("name", row.text("songName"))
            .put("singerList", row.optJSONArray("artists"))
            .put("img1", row.optJSONArray("albumImgs")?.optJSONObject(0)?.text("img"))
            .put("duration", chartDuration(row.text("length")))
            .put("audioFormats", formats)
    }

    private fun chartDuration(value: String?): Long? {
        val parts = value?.split(':')?.takeIf { it.size in 2..3 } ?: return null
        val numbers = parts.map { it.toLongOrNull()?.takeIf { part -> part in 0..1440 } ?: return null }
        if (numbers.drop(1).any { it >= 60 }) return null
        return numbers.fold(0L) { seconds, part -> seconds * 60 + part }.takeIf { it in 1..86_400 }
    }

    private fun parseTracks(rows: JSONArray, page: Int, size: Int): List<MusicTrack> =
        LxMiguCatalog.parse(
            JSONObject().put("code", "000000").put("songResultData", JSONObject().put("resultList", rows)),
            page, size,
        ).items

    override suspend fun playlists(page: Int, pageSize: Int): MusicPage<MusicPlaylistSummary> =
        discoveryPlaylistPage(id = null, page = page)

    override suspend fun categories(): Map<String, Long> {
        val groups = read("pc/v1.0/template/musiclistplaza-taglist/release").optJSONArray("data") ?: return emptyMap()
        val ids = mutableSetOf<Long>()
        return buildMap {
            for (group in groups.objects()) {
                for (entry in group.optJSONArray("content").objects()) {
                    val texts = entry.optJSONArray("texts") ?: continue
                    val name = texts.optString(0).trim().takeUnless { it.isBlank() || it == "null" } ?: continue
                    val id = texts.optLong(1).takeIf { it > 0 } ?: continue
                    if (name !in this && name !in setOf("推荐歌单", "排行榜", displayName) && ids.add(id)) put(name, id)
                }
            }
        }
    }

    override suspend fun categoryPlaylists(id: Long): List<MusicPlaylistSummary> = discoveryPlaylistPage(id, 1).items

    override suspend fun discoveryPlaylistPage(id: Long?, page: Int): MusicPage<MusicPlaylistSummary> {
        val tag = id
        require(page > 0 && (tag == null || tag > 0))
        val data = if (tag == null) {
            read("pc/bmw/page-data/playlist-square-recommend/v1.0", "templateVersion" to "2", "pageNo" to page.toString())
        } else {
            read(
                "pc/v1.0/template/musiclistplaza-listbytag/release",
                "templateVersion" to "2", "pageNumber" to page.toString(), "tagId" to tag.toString(),
            )
        }.optJSONObject("data") ?: return MusicPage(emptyList(), page, 30, hasMore = false)
        val rows = data.optJSONArray("contents")?.let { nodes ->
            playlistNodes(nodes).mapNotNull { it.playlist(it.positiveId("resId"), "txt", "img", "txt2") }.toList()
        } ?: data.optJSONArray("contentItemList")?.let { sections ->
            sections.optJSONObject(1)?.optJSONArray("itemList")?.objects()?.mapNotNull { row ->
                val contentId = row.optJSONObject("logEvent")?.positiveId("contentId") ?: return@mapNotNull null
                row.playlist(contentId, "title", "imageUrl", null)
            }?.toList().orEmpty()
        }.orEmpty()
        // The LX catalog list does not publish totals or reliable page sizes.
        return MusicPage(rows.distinctBy { it.id }, page, 30, hasMore = rows.isNotEmpty())
    }

    override suspend fun playlistDetail(playlist: MusicPlaylistSummary, page: Int, pageSize: Int): MusicPlaylistDetail {
        val id = playlist.id.value
        require(playlist.id.sourceId == sourceId && id.toLongOrNull()?.let { it > 0 && it.toString() == id } == true &&
            playlist.privateLibraryScope == null && playlist.privateCollectionId == null &&
            playlist.playlistWriteScope == null && playlist.isEditable != true)
        require(page > 0 && pageSize > 0)
        val size = pageSize.coerceAtMost(30)
        return coroutineScope {
            val metadata = if (page == 1) async {
                try {
                    val data = read("MIGUM3.0/resource/playlist/v2.0", "playlistId" to id, host = "c.musicapp.migu.cn")
                        .optJSONObject("data") ?: return@async playlist
                    playlist.copy(
                        title = data.text("title") ?: playlist.title,
                        artworkUrl = cover(data.optJSONObject("imgItem")?.text("img")) ?: playlist.artworkUrl,
                        creatorName = data.text("ownerName") ?: playlist.creatorName,
                        description = data.text("summary") ?: playlist.description,
                        playCount = data.optJSONObject("opNumItem")?.optLong("playNum", -1)?.takeIf { it >= 0 } ?: playlist.playCount,
                    )
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Metadata enrichment is optional; keep card summary so the track list still opens.
                    playlist
                }
            } else null
            val songs = read(
                "MIGUM3.0/resource/playlist/song/v2.0",
                "pageNo" to page.toString(), "pageSize" to size.toString(), "playlistId" to id,
            ).optJSONObject("data") ?: JSONObject()
            val rows = songs.optJSONArray("songList") ?: JSONArray()
            val total = songs.optLong("totalCount", -1L).takeIf { it >= 0 && (it > 0 || rows.length() == 0) }
            val summary = metadata?.await() ?: playlist
            MusicPlaylistDetail(
                summary.copy(trackCount = total?.takeIf { it <= Int.MAX_VALUE }?.toInt() ?: summary.trackCount),
                parseTracks(rows, page, size),
                total,
                hasMore = rows.length() > 0 && (total?.let { page.toLong() * size < it } ?: (rows.length() >= size)),
            )
        }
    }

    private fun playlistNodes(nodes: JSONArray, depth: Int = 0): Sequence<JSONObject> =
        if (depth == 24) emptySequence() else nodes.objects().flatMap { node ->
            val children = node.optJSONArray("contents")
            when {
                children != null -> playlistNodes(children, depth + 1)
                node.optString("resType") == "2021" -> sequenceOf(node)
                else -> emptySequence()
            }
        }

    private fun JSONObject.playlist(id: String?, title: String, artwork: String, description: String?): MusicPlaylistSummary? {
        return MusicPlaylistSummary(
            MusicResourceId(sourceId, id ?: return null), text(title) ?: return null, cover(text(artwork)),
            description = description?.let { text(it) }, isEditable = false,
        )
    }

    private fun cover(value: String?): String? = value?.let {
        if (it.length > 4096 || it.any(Char::isISOControl)) return null
        "https://d.musicapp.migu.cn/".toHttpUrl().resolve(it)?.takeIf { url ->
            url.isHttps && url.username.isEmpty() && url.password.isEmpty()
        }?.toString()
    }

    private suspend fun read(path: String, vararg query: Pair<String, String>, host: String = "app.c.nf.migu.cn"): JSONObject {
        val url = "https://$host/$path".toHttpUrl().newBuilder().apply {
            query.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build()
        val request = Request.Builder().url(url)
            .header("Referer", "https://m.music.migu.cn/")
            .header("User-Agent", "Mozilla/5.0 (iPhone; CPU iPhone OS 13_2_3 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/13.0.3 Mobile/15E148 Safari/604.1")
            .build()
        return lxCatalogCall(http, request) { response ->
            if (!response.isSuccessful) throw IOException("咪咕目录 HTTP ${response.code}")
            try {
                JSONObject(response.body.byteStream().readBoundedBytes(LX_SONG_RESPONSE_LIMIT).toString(Charsets.UTF_8))
                    .also { if (it.optString("code") != "000000") throw IOException("咪咕目录请求失败") }
            } catch (error: org.json.JSONException) {
                throw IOException("咪咕目录响应格式异常", error)
            }
        }
    }
}

private fun JSONArray?.objects(): Sequence<JSONObject> =
    if (this == null) emptySequence() else (0 until length()).asSequence().mapNotNull(::optJSONObject)

private fun JSONObject.text(field: String): String? =
    (opt(field) as? String)?.trim()?.takeUnless { it.isBlank() || it.equals("null", ignoreCase = true) }

private fun JSONObject.positiveId(field: String): String? =
    optLong(field).takeIf { it > 0 }?.toString()
