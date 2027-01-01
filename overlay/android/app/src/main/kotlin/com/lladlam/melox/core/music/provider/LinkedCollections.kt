package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.music.model.*
import com.lladlam.melox.core.plugin.PluginMusicProvider

/** Only identifiers from the reviewed plugin's own namespace may re-enter the LX catalog. */
internal fun collectionCatalogId(source: MusicSource, plugin: SourceId, id: MusicResourceId): MusicResourceId {
    require(id.sourceId == plugin)
    val key = id.value
    when (source) {
        MusicSource.QQMusic -> require(key.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        MusicSource.Kugou, MusicSource.KugouLite, MusicSource.Kuwo -> require(key.all { it in '0'..'9' } && (key.toLongOrNull() ?: 0) > 0)
        else -> error("不支持的收藏平台")
    }
    return MusicResourceId(source, key)
}

internal class LinkedCollections(
    private val source: MusicSource,
    private val plugin: PluginMusicProvider,
    val current: () -> Boolean,
) : LibraryCollectionCapability {
    override val offersSavedAlbums get() = plugin.offersSavedAlbums
    override val offersFollowedArtists get() = plugin.offersFollowedArtists

    override suspend fun savedAlbums(page: Int, pageSize: Int): MusicPage<MusicAlbumSummary> {
        check(offersSavedAlbums && current())
        val data = plugin.savedAlbums(page, pageSize, current)
        check(current())
        return data.copy(items = data.items.map { album ->
            album.copy(id = collectionCatalogId(source, plugin.sourceId, album.id))
        })
    }

    override suspend fun followedArtists(page: Int, pageSize: Int): MusicPage<MusicArtistSummary> {
        check(offersFollowedArtists && current())
        val data = plugin.followedArtists(page, pageSize, current)
        check(current())
        return data.copy(items = data.items.map { artist ->
            artist.copy(id = collectionCatalogId(source, plugin.sourceId, artist.id))
        })
    }
}
