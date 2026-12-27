package com.lladlam.melox.core.network

import com.lladlam.melox.core.music.model.MusicPage
import org.json.JSONObject

/** Preserve the service's paging information until after parsing and before writing a local snapshot. */
internal class CollectionPageInfo(private val page: Int, private val size: Int) {
    private var total: Long? = null
    private var more: Boolean? = null
    private var rawSize = -1

    fun capture(response: JSONObject, count: Int) {
        require(page > 0 && size > 0)
        check(count in 0..size)
        total = response.optLong("count", -1).takeIf { it >= 0 }
        more = response.opt("hasMore") as? Boolean ?: response.opt("more") as? Boolean
        rawSize = count
    }

    fun <T> checked(rows: List<T>): MusicPage<T> {
        check(rows.size == rawSize) { "收藏中存在无法识别的条目" }
        val end = (page - 1L) * size + rawSize
        val next = more ?: total?.let { end < it } ?: (rawSize == size)
        check(!next || rawSize == size) { "收藏分页不完整" }
        check(total?.let { if (next) end < it else end == it } != false) { "收藏数量已变更" }
        return MusicPage(rows, page, size, total, next)
    }
}
