package com.lladlam.melox.ui.layout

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
}
