package com.lladlam.melox.ui.player

import androidx.compose.ui.unit.dp
import com.lladlam.melox.ui.layout.MeloXDeviceProfile
import com.lladlam.melox.ui.layout.MeloXWindowHeightClass
import com.lladlam.melox.ui.layout.MeloXWindowInfo
import com.lladlam.melox.ui.layout.MeloXWindowWidthClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MeloXTabletReferenceLayoutTest {
    @Test
    fun wideArtworkSharesExactCenterWithLeftColumn() {
        for ((width, height) in listOf(820 to 500, 940 to 680, 1120 to 800, 1360 to 840)) {
            val edge = meloXLandscapeArtworkSize(width.dp, height.dp, twoPane = true)
            val center = meloXTabletArtworkCenterXFrac(width.dp) * width
            val leftWidth = (width - MeloXTabletLandscapeColumnGap.value) * MeloXTabletReferenceColumnWeight
            assertEquals(leftWidth / 2, center, 0.001f)
            assertTrue(edge.value <= leftWidth - 24)
            assertEquals(
                meloXTabletArtworkTop(height.dp).value + edge.value / 2,
                meloXTabletLandscapeArtworkCenterYFrac(width.dp, height.dp) * height,
                0.001f,
            )
        }
    }

    @Test
    fun shortWindowsShrinkTheCoverWithoutAffectingThePhoneFormula() {
        val tablet = meloXLandscapeArtworkSize(690.dp, 385.dp, twoPane = true)
        assertTrue(tablet.value < 150)
        val phone = meloXLandscapeArtworkSize(840.dp, 390.dp, twoPane = false)
        assertEquals(331.5f, phone.value, 0.01f)
    }

    @Test
    fun submittedSixteenByTenReferenceMatchesCoverAtNormalScale() {
        // User's 2048x1280 AM++ frame: cover x=107, y=149, edge=705.
        // At Android density 1.6, the window is 1280x800dp, with 20dp
        // horizontal insets applied identically to the scene and shared artwork.
        val width = 1240.dp
        val height = 800.dp
        val edge = meloXLandscapeArtworkSize(width, height, twoPane = true).value * 1.6f
        val x = (20 + width.value * meloXTabletArtworkCenterXFrac(width)) * 1.6f - edge / 2
        val y = meloXTabletArtworkTop(height).value * 1.6f
        assertEquals(107f, x, 3f)
        assertEquals(149f, y, 2f)
        assertEquals(705f, edge, 3f)
    }

    @Test
    fun catalogColumnsOnlyUsesMultiColumnOnTabletTwoPane() {
        fun info(width: MeloXWindowWidthClass, landscape: Boolean, device: MeloXDeviceProfile): MeloXWindowInfo {
            // The per-class grid meloXWindowInfoForSize hands out: 2 / 3 / 4 columns.
            val columns = when (width) {
                MeloXWindowWidthClass.Compact -> 2
                MeloXWindowWidthClass.Medium -> 3
                MeloXWindowWidthClass.Expanded -> 4
            }
            return MeloXWindowInfo(
                width, MeloXWindowHeightClass.Medium, landscape, 20.dp, 1100.dp, columns, device, false, true,
            )
        }
        val expanded = MeloXWindowWidthClass.Expanded
        val medium = MeloXWindowWidthClass.Medium
        val compact = MeloXWindowWidthClass.Compact
        val tablet = MeloXDeviceProfile.Tablet
        // A tablet keeps the adaptive grid in every two-pane (non-compact) window, landscape or not.
        assertEquals(4, info(expanded, true, tablet).catalogColumns)
        assertEquals(4, info(expanded, false, tablet).catalogColumns)
        assertEquals(3, info(medium, true, tablet).catalogColumns)
        // A compact tablet window is single-pane, so it falls back to one column.
        assertEquals(1, info(compact, true, tablet).catalogColumns)
        // Phones and car head units never use the tablet catalog, however wide the window is.
        for (device in listOf(MeloXDeviceProfile.Phone, MeloXDeviceProfile.CarHeadUnit)) {
            assertEquals(1, info(expanded, true, device).catalogColumns)
            assertEquals(1, info(expanded, false, device).catalogColumns)
            assertEquals(1, info(medium, true, device).catalogColumns)
        }
    }
}
