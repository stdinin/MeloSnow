package com.lladlam.melox.ui.sonify.library

/**
 * A tablet's existing list/detail shell keeps the most recent browsing page in
 * the primary pane. Opened collections and songs are shown in the secondary
 * pane; nested destinations form a separate back path.
 */
internal val SonifyLibraryRoute.isTabletDetail: Boolean
    get() = when (this) {
        is SonifyLibraryRoute.Playlist,
        is SonifyLibraryRoute.Album,
        is SonifyLibraryRoute.Artist,
        is SonifyLibraryRoute.Songs,
        SonifyLibraryRoute.DailyRecommendations,
        SonifyLibraryRoute.FavoriteSongs,
        SonifyLibraryRoute.DownloadProgress -> true
        else -> false
    }

internal fun List<SonifyLibraryRoute>.tabletPrimaryIndex(): Int =
    indexOfLast { !it.isTabletDetail }.coerceAtLeast(0)

internal fun MutableList<SonifyLibraryRoute>.dismissTabletDetails() {
    val primaryIndex = tabletPrimaryIndex()
    while (lastIndex > primaryIndex) removeAt(lastIndex)
}

internal fun MutableList<SonifyLibraryRoute>.pushLibraryRoute(
    route: SonifyLibraryRoute,
    split: Boolean,
    fromDetail: Boolean,
) {
    if (split && !fromDetail) dismissTabletDetails()
    if (!split || lastOrNull() != route) add(route)
}

internal fun MutableList<SonifyLibraryRoute>.popLibraryRoute(
    split: Boolean,
    fromDetail: Boolean,
) {
    if (split && !fromDetail) dismissTabletDetails()
    if (size > 1) removeAt(lastIndex)
}
