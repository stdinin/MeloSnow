package com.lladlam.melox.core.provider.netease

import com.lladlam.melox.core.music.model.MusicAlbumSummary
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicArtistSummary
import com.lladlam.melox.core.music.model.MusicPage
import com.lladlam.melox.core.music.model.MusicPlaylistSummary
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.network.lxNeteaseText
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

private fun secureNeteaseUrl(raw: String?): String? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    return if (trimmed.startsWith("http://")) "https://${trimmed.removePrefix("http://")}" else trimmed
}

// LX only requests a total on page one; subsequent pages can report zero
// even when they contain rows. Keep the raw page width, not the filtered count.
private fun neteaseSearchRows(result: JSONObject, key: String): JSONArray =
    result.optJSONArray(key) ?: if (result.isNull(key)) JSONArray()
    else throw IOException("LX wy invalid search result: $key")

private fun neteaseSearchTotal(result: JSONObject, key: String, rawCount: Int): Long? =
    result.optLong(key, -1L).takeIf { it > 0L || (it == 0L && rawCount == 0) }

private fun neteaseHasMore(
    result: JSONObject,
    page: Int,
    pageSize: Int,
    itemCount: Int,
    total: Long?,
): Boolean {
    if (itemCount == 0) return false
    (result.opt("hasMore") as? Boolean)?.let { return it }
    if (total != null) return page.toLong() * pageSize < total
    return itemCount >= pageSize
}

internal fun parseNeteasePlaylistSearchPage(
    result: JSONObject,
    page: Int,
    pageSize: Int,
): MusicPage<MusicPlaylistSummary> {
    val array = neteaseSearchRows(result, "playlists")
    val items = buildList {
        for (index in 0 until array.length()) {
            val row = array.optJSONObject(index) ?: continue
            val id = row.optLong("id", -1L)
            if (id <= 0L) continue
            add(
                MusicPlaylistSummary(
                    id = MusicResourceId(MusicSource.Netease, id.toString()),
                    title = row.lxNeteaseText("name") ?: "未命名歌单",
                    artworkUrl = secureNeteaseUrl(row.lxNeteaseText("coverImgUrl") ?: row.lxNeteaseText("picUrl")),
                    creatorName = row.optJSONObject("creator")?.lxNeteaseText("nickname"),
                    description = row.lxNeteaseText("description"),
                    trackCount = row.optInt("trackCount", -1).takeIf { it >= 0 },
                    playCount = row.optLong("playCount", -1L).takeIf { it >= 0L },
                ),
            )
        }
    }
    val total = neteaseSearchTotal(result, "playlistCount", array.length())
    return MusicPage(
        items = items.distinctBy { it.id },
        page = page,
        pageSize = pageSize,
        total = total,
        hasMore = neteaseHasMore(result, page, pageSize, array.length(), total),
    )
}

internal fun parseNeteaseAlbumSearchPage(
    result: JSONObject,
    page: Int,
    pageSize: Int,
): MusicPage<MusicAlbumSummary> {
    val array = neteaseSearchRows(result, "albums")
    val items = buildList {
        for (index in 0 until array.length()) {
            val row = array.optJSONObject(index) ?: continue
            val id = row.optLong("id", -1L)
            if (id <= 0L) continue
            val artists = buildList {
                val list = row.optJSONArray("artists")
                if (list != null) {
                    for (i in 0 until list.length()) {
                        val artistObj = list.optJSONObject(i) ?: continue
                        val name = artistObj.lxNeteaseText("name") ?: continue
                        val artistId = artistObj.optLong("id", -1L).takeIf { it > 0L }
                            ?.let { MusicResourceId(MusicSource.Netease, it.toString()) }
                        add(MusicArtistRef(id = artistId, name = name))
                    }
                }
                if (isEmpty()) {
                    val primary = row.optJSONObject("artist")
                    val name = primary?.lxNeteaseText("name")
                    if (name != null) {
                        val artistId = primary.optLong("id", -1L).takeIf { it > 0L }
                            ?.let { MusicResourceId(MusicSource.Netease, it.toString()) }
                        add(MusicArtistRef(id = artistId, name = name))
                    }
                }
            }
            add(
                MusicAlbumSummary(
                    id = MusicResourceId(MusicSource.Netease, id.toString()),
                    title = row.lxNeteaseText("name") ?: "未命名专辑",
                    artworkUrl = secureNeteaseUrl(row.lxNeteaseText("picUrl") ?: row.lxNeteaseText("blurPicUrl")),
                    artists = artists,
                    trackCount = row.optLong("size", -1L).takeIf { it >= 0L },
                ),
            )
        }
    }
    val total = neteaseSearchTotal(result, "albumCount", array.length())
    return MusicPage(
        items = items.distinctBy { it.id },
        page = page,
        pageSize = pageSize,
        total = total,
        hasMore = neteaseHasMore(result, page, pageSize, array.length(), total),
    )
}

internal fun parseNeteaseArtistSearchPage(
    result: JSONObject,
    page: Int,
    pageSize: Int,
): MusicPage<MusicArtistSummary> {
    val array = neteaseSearchRows(result, "artists")
    val items = buildList {
        for (index in 0 until array.length()) {
            val row = array.optJSONObject(index) ?: continue
            val id = row.optLong("id", -1L)
            if (id <= 0L) continue
            val alias = row.optJSONArray("alias")?.let { aliases ->
                (0 until aliases.length())
                    .mapNotNull { i -> (aliases.opt(i) as? String)?.trim()?.takeIf(String::isNotEmpty) }
                    .joinToString(" / ")
                    .takeIf(String::isNotEmpty)
            }
            add(
                MusicArtistSummary(
                    id = MusicResourceId(MusicSource.Netease, id.toString()),
                    name = row.lxNeteaseText("name") ?: "未知歌手",
                    artworkUrl = secureNeteaseUrl(row.lxNeteaseText("img1v1Url") ?: row.lxNeteaseText("picUrl")),
                    description = alias,
                    songCount = row.optLong("musicSize", -1L).takeIf { it >= 0L },
                    albumCount = row.optLong("albumSize", -1L).takeIf { it >= 0L },
                ),
            )
        }
    }
    val total = neteaseSearchTotal(result, "artistCount", array.length())
    return MusicPage(
        items = items.distinctBy { it.id },
        page = page,
        pageSize = pageSize,
        total = total,
        hasMore = neteaseHasMore(result, page, pageSize, array.length(), total),
    )
}
