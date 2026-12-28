package com.lladlam.melox.ui.layout

import kotlin.math.roundToInt

/**
 * Pure layout density policy for phone (Xiaomi 13) and tablet (Redmi Pad Pro) library panes.
 *
 * Uses the actual measured pane width (accounting for side-rail navigation and dual-pane dividers)
 * plus system font scale so text never clips or wraps awkwardly under accessibility scaling, while
 * keeping phone portrait layouts strictly single-column.
 */
internal object MeloSnowTabletGridPolicy {
    /**
     * Rounds sub-dp measured dimensions consistently with [rememberMeloXWindowInfo] before evaluating
     * [tabletUsesListDetail], preventing 1px split-boundary drift during multi-window resizes.
     */
    fun usesListDetail(widthDp: Float, heightDp: Float, enabled: Boolean): Boolean =
        tabletUsesListDetail(widthDp.roundToInt(), heightDp.roundToInt(), enabled)

    /**
     * Column count for album/artist cover collections inside the active library pane.
     *
     * - Phone portrait (e.g. Xiaomi 13 @ 393dp): always 1 column (preserves original compact row).
     * - Narrow split-screen (< 520dp): 1 column.
     * - Tablet landscape left pane / 50-50 split (520..739dp): 2 columns.
     * - Tablet portrait (e.g. Redmi Pad Pro @ 800dp): 3 columns.
     * - Tablet full-width landscape (e.g. Redmi Pad Pro @ 1280dp, split disabled): 4 columns.
     */
    fun libraryCollectionColumns(
        paneWidthDp: Int,
        fontScale: Float = 1f,
        deviceProfile: MeloXDeviceProfile = MeloXDeviceProfile.Tablet,
    ): Int {
        if (paneWidthDp <= 0) return 1
        if (deviceProfile == MeloXDeviceProfile.Phone && paneWidthDp < 600) return 1
        val effectiveWidth = if (fontScale > 1.15f) {
            (paneWidthDp / (fontScale / 1.15f)).roundToInt()
        } else {
            paneWidthDp
        }
        val base = when {
            effectiveWidth >= 1040 -> 4
            effectiveWidth >= 740 -> 3
            effectiveWidth >= 520 -> 2
            else -> 1
        }
        return if (deviceProfile == MeloXDeviceProfile.Phone) base.coerceAtMost(2) else base
    }

    /**
     * Column count for song rows (Liked Songs / Listening History) inside the active library pane.
     *
     * - Phone (portrait or landscape): always 1 column so track metadata and duration never crowd.
     * - Tablet split-pane (left pane) or narrow window (< 640dp): 1 column alongside the detail pane.
     * - Tablet portrait / full-width landscape (>= 640dp, readable font scale): 2 columns.
     */
    fun librarySongColumns(
        paneWidthDp: Int,
        inSplitPane: Boolean,
        fontScale: Float = 1f,
        deviceProfile: MeloXDeviceProfile = MeloXDeviceProfile.Tablet,
    ): Int {
        if (deviceProfile == MeloXDeviceProfile.Phone) return 1
        if (inSplitPane) return 1
        if (fontScale > 1.25f) return 1
        return if (paneWidthDp >= 640) 2 else 1
    }
}
