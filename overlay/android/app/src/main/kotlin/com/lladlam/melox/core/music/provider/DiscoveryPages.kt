package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.music.model.MusicPage

/** One category's loaded pages. Old results keep their order when the server overlaps pages. */
internal data class DiscoveryPages<T>(
    val items: List<T> = emptyList(),
    val nextPage: Int = 1,
    val hasMore: Boolean = true,
) {
    fun append(page: MusicPage<T>, key: (T) -> Any): DiscoveryPages<T> {
        require(page.page == nextPage)
        val rows = (items + page.items).distinctBy(key)
        val advancing = page.total != null || rows.size > items.size
        return DiscoveryPages(rows, nextPage + 1, page.hasMore && advancing && nextPage < 100)
    }
}
