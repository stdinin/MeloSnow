package com.lladlam.melox.ui.layout

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MeloSnowTabletWindowPolicyTest {
    // Representative 16:10 tablet dp bounds, not a claim about a specific ROM's density.
    @Test
    fun landscapeTabletUsesExistingTwoPanePlayerAndExpandedGrid() {
        for ((width, height) in listOf(1280 to 800, 1024 to 640, 960 to 600)) {
            val window = meloXWindowInfoForSize(width, height)
            assertEquals(MeloXDeviceProfile.Tablet, window.deviceProfile)
            assertEquals(MeloXWindowWidthClass.Expanded, window.widthClass)
            assertEquals(4, window.gridColumns)
            assertTrue(window.isLandscape)
            assertTrue(window.supportsPlayerTwoPane)
            assertFalse(window.ultrawidePlayer)
        }
    }

    @Test
    fun portraitTabletRetainsWideBrowsingButDoesNotActivateLandscapePlayer() {
        val window = meloXWindowInfoForSize(800, 1280)
        assertEquals(MeloXDeviceProfile.Tablet, window.deviceProfile)
        assertEquals(3, window.gridColumns)
        assertTrue(window.supportsTwoPane)
        assertFalse(window.isLandscape)
        assertFalse(window.supportsPlayerTwoPane)
        assertFalse(window.ultrawidePlayer)
    }

    @Test
    fun contentWidthNotWholeWindowDeterminesMeasuredPaneGrid() {
        // A 1280dp window split into two 640dp panes remains a three-column
        // browsing grid, or two columns once a side rail reduces the pane.
        assertEquals(3, meloXWindowInfoForSize(640, 800).gridColumns)
        val withRail = meloXWindowInfoForSize(560, 800)
        assertEquals(2, withRail.gridColumns)
        assertFalse(withRail.supportsTwoPane)
        assertFalse(withRail.supportsPlayerTwoPane)
    }

    @Test
    fun phoneAndNarrowMultiWindowKeepSinglePanePlayer() {
        for ((width, height) in listOf(393 to 873, 873 to 393, 500 to 710)) {
            val window = meloXWindowInfoForSize(width, height)
            assertEquals(MeloXDeviceProfile.Phone, window.deviceProfile)
            assertFalse(window.supportsPlayerTwoPane)
            assertFalse(window.ultrawidePlayer)
        }
    }

    @Test
    fun tabletClassificationAloneDoesNotEnablePlayerPanes() {
        assertFalse(meloXWindowInfoForSize(820, 600).supportsPlayerTwoPane)
        assertFalse(meloXWindowInfoForSize(870, 460).supportsPlayerTwoPane)
        assertTrue(meloXWindowInfoForSize(840, 480).supportsPlayerTwoPane)
    }

    @Test
    fun disablingSplitRespectsUserPreferenceAndCarLayoutStillWorks() {
        assertFalse(meloXWindowInfoForSize(1280, 800, splitEnabled = false).supportsPlayerTwoPane)
        val car = meloXWindowInfoForSize(1280, 400)
        assertTrue(car.supportsPlayerTwoPane)
        assertTrue(car.ultrawidePlayer)
    }

    @Test
    fun fullPlayerWindowReferenceTabletLayoutIsDecoupledFromSplitToggle() {
        // The full-screen player is not a child of the catalog pane, so its reference tablet
        // layout ignores the split-screen preference. 819x512 is only a Medium width class:
        // without the reference player it would stay single-pane even with the split enabled.
        for ((width, height) in listOf(1280 to 800, 1024 to 640, 819 to 512)) {
            for (splitEnabled in listOf(false, true)) {
                val window = meloXWindowInfoForSize(
                    width, height, splitEnabled = splitEnabled, fullPlayerWindow = true,
                )
                assertTrue(window.referenceTabletPlayer)
                assertEquals(MeloXDeviceProfile.Tablet, window.deviceProfile)
                assertTrue(window.supportsPlayerTwoPane)
                assertFalse(window.ultrawidePlayer)
            }
        }
    }

    @Test
    fun fullPlayerWindowKeepsOriginalPlayerForShortOrPhoneShapedWindows() {
        // 840x320 (too short), 550x800 (narrow portrait split), 844x390 (phone landscape)
        // keep the original player regardless of the split-screen preference.
        for ((width, height) in listOf(840 to 320, 550 to 800, 844 to 390)) {
            for (splitEnabled in listOf(false, true)) {
                val window = meloXWindowInfoForSize(
                    width, height, splitEnabled = splitEnabled, fullPlayerWindow = true,
                )
                assertFalse(window.referenceTabletPlayer)
                assertEquals(MeloXDeviceProfile.Phone, window.deviceProfile)
                assertFalse(window.supportsPlayerTwoPane)
            }
        }
    }

    @Test
    fun fullPlayerWindowDemotesNonReferenceTabletToPhoneProfile() {
        // A portrait tablet keeps the original player and reads as a phone there, while the
        // browsing shell still classifies the same window as a tablet.
        val player = meloXWindowInfoForSize(800, 1280, fullPlayerWindow = true)
        assertFalse(player.referenceTabletPlayer)
        assertEquals(MeloXDeviceProfile.Phone, player.deviceProfile)
        assertFalse(player.supportsPlayerTwoPane)
        assertEquals(1, player.catalogColumns)
        assertEquals(MeloXDeviceProfile.Tablet, meloXWindowInfoForSize(800, 1280).deviceProfile)
    }

    @Test
    fun catalogColumnsFollowTabletProfileAndTwoPaneSupport() {
        // Tablet + two-pane content keeps the adaptive grid (4 landscape / 3 portrait or medium).
        assertEquals(4, meloXWindowInfoForSize(1280, 800).catalogColumns)
        assertEquals(3, meloXWindowInfoForSize(800, 1280).catalogColumns)
        assertEquals(3, meloXWindowInfoForSize(640, 800).catalogColumns)
        // Phones stay single-column even when wide enough for two panes.
        for ((width, height) in listOf(393 to 873, 873 to 393, 500 to 710, 844 to 390)) {
            assertEquals(1, meloXWindowInfoForSize(width, height).catalogColumns)
        }
        // A car head unit is not a tablet catalog either.
        assertEquals(1, meloXWindowInfoForSize(1280, 400).catalogColumns)
        // A Tablet profile without two-pane content falls back to one column. The 9-argument
        // constructor also proves old call sites default to the non-reference player.
        val narrowTablet = MeloXWindowInfo(
            MeloXWindowWidthClass.Compact, MeloXWindowHeightClass.Medium, true, 20.dp, 600.dp, 2,
            MeloXDeviceProfile.Tablet, ultrawideGeometry = false, splitScreenEnabled = true,
        )
        assertFalse(narrowTablet.supportsTwoPane)
        assertEquals(1, narrowTablet.catalogColumns)
        assertFalse(narrowTablet.referenceTabletPlayer)
        assertFalse(narrowTablet.supportsPlayerTwoPane)
    }
}
