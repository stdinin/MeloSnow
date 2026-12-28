package com.lladlam.melox.ui.layout

import kotlin.math.roundToInt

internal const val TabletMinimumPaneDp = 360
private const val ExpandedWidthDp = 840
private const val MinimumLandscapeHeightDp = 420

/** Uses available window dp, including in multi-window mode. */
internal fun tabletUsesListDetail(widthDp: Int, heightDp: Int, enabled: Boolean): Boolean =
    enabled && widthDp > heightDp && widthDp >= ExpandedWidthDp && heightDp >= MinimumLandscapeHeightDp

/** Returns the physical divider position, keeping both panes usable after a resize. */
internal fun tabletPaneBoundary(width: Int, minimum: Int, fraction: Float): Int {
    val limit = minimum.coerceIn(0, width / 2)
    return (width * fraction).roundToInt().coerceIn(limit, width - limit)
}
