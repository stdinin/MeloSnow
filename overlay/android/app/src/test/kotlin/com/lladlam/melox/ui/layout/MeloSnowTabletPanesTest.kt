package com.lladlam.melox.ui.layout

import org.junit.Assert.*
import org.junit.Test

class MeloSnowTabletPanesTest {
    @Test fun measuredWindowControlsWhetherTwoPanesFit() {
        assertFalse(tabletUsesListDetail(393, 873, true))
        assertFalse(tabletUsesListDetail(873, 393, true))
        assertFalse(tabletUsesListDetail(800, 1280, true))
        assertFalse(tabletUsesListDetail(839, 500, true))
        assertTrue(tabletUsesListDetail(840, 500, true))
        assertTrue(tabletUsesListDetail(1280, 800, true))
        assertFalse(tabletUsesListDetail(1280, 800, false))
    }

    @Test fun draggingAndWindowResizeRespectMinimumWidths() {
        assertEquals(512, tabletPaneBoundary(1280, 360, .4f))
        assertEquals(360, tabletPaneBoundary(840, 360, .4f))
        assertEquals(480, tabletPaneBoundary(840, 360, .9f))
        assertEquals(250, tabletPaneBoundary(500, 360, .9f))
    }
}
