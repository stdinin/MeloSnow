package com.lladlam.melox.ui.layout

import androidx.compose.ui.unit.dp
import com.lladlam.melox.ui.player.MeloXReferenceTabletControlsHeight
import com.lladlam.melox.ui.player.meloXLandscapeArtworkSize
import com.lladlam.melox.ui.player.meloXTabletArtworkCenterXFrac
import com.lladlam.melox.ui.player.meloXTabletArtworkTop
import com.lladlam.melox.ui.player.meloXTabletLandscapeArtworkCenterYFrac
import com.lladlam.melox.ui.sonify.library.SonifyAlbumTarget
import com.lladlam.melox.ui.sonify.library.SonifyArtistTarget
import com.lladlam.melox.ui.sonify.library.SonifyLibraryRoute
import com.lladlam.melox.ui.sonify.library.popLibraryRoute
import com.lladlam.melox.ui.sonify.library.pushLibraryRoute
import com.lladlam.melox.ui.sonify.library.tabletPrimaryIndex
import org.junit.Assert.*
import org.junit.Test

/** Device compatibility matrix geometry and navigation QA tests for Xiaomi 13 & Redmi Pad Pro. */
class MeloSnowDeviceCompatibilityMatrixTest {
    @Test
    fun xiaomi13PortraitAndLandscapeRemainSinglePaneWithoutClipping() {
        // Xiaomi 13 (6.36", 1080x2400 @ ~414ppi -> ~393x873dp portrait, ~873x393dp landscape)
        val portrait = meloXWindowInfoForSize(393, 873)
        assertEquals(MeloXDeviceProfile.Phone, portrait.deviceProfile)
        assertEquals(MeloXWindowWidthClass.Compact, portrait.widthClass)
        assertFalse(tabletUsesListDetail(393, 873, enabled = true))
        assertFalse(portrait.supportsPlayerTwoPane)

        val landscape = meloXWindowInfoForSize(873, 393)
        assertEquals(MeloXDeviceProfile.Phone, landscape.deviceProfile)
        assertFalse(tabletUsesListDetail(873, 393, enabled = true))
        assertFalse(landscape.supportsPlayerTwoPane)
    }

    @Test
    fun redmiPadProLandscapePortraitAndSplitScreenTransitionsStayWithinBounds() {
        // Redmi Pad Pro (12.1", 2560x1600 -> 1024x640dp or 1280x800dp depending on HyperOS display scaling)
        for ((w, h) in listOf(1280 to 800, 1024 to 640)) {
            assertTrue("Expected two-pane list/detail for ${w}x${h}dp", tabletUsesListDetail(w, h, enabled = true))
            val info = meloXWindowInfoForSize(w, h)
            assertEquals(MeloXDeviceProfile.Tablet, info.deviceProfile)
            assertEquals(MeloXWindowWidthClass.Expanded, info.widthClass)
            assertTrue(info.supportsPlayerTwoPane)

            // Dragging divider across full range keeps both panes >= 360dp
            for (fraction in listOf(0.05f, 0.35f, 0.5f, 0.65f, 0.95f)) {
                val boundary = tabletPaneBoundary(w, TabletMinimumPaneDp, fraction)
                assertTrue("Left pane too narrow ($boundary) at fraction=$fraction", boundary >= TabletMinimumPaneDp)
                assertTrue("Right pane too narrow (${w - boundary}) at fraction=$fraction", w - boundary >= TabletMinimumPaneDp)
            }

            // Reference landscape player layout keeps artwork and compact controls inside window height
            val artworkSize = meloXLandscapeArtworkSize(w.dp, h.dp, twoPane = true)
            val artworkTop = meloXTabletArtworkTop(h.dp)
            val controlGap = (h.dp * .032f).coerceIn(12.dp, 30.dp)
            val controlsBlock = (42 + 2 + MeloXReferenceTabletControlsHeight).dp
            val controlsBottom = artworkTop + artworkSize + controlGap + controlsBlock
            assertTrue("Artwork clipped at top ($artworkTop) for ${w}x${h}dp", artworkTop >= 12.dp)
            assertTrue("Controls clipped at bottom ($controlsBottom > ${h}dp)", controlsBottom <= h.dp)
            assertTrue(meloXTabletArtworkCenterXFrac(w.dp) in 0.1f..0.5f)
            assertEquals(
                (artworkTop + artworkSize / 2f).value,
                meloXTabletLandscapeArtworkCenterYFrac(w.dp, h.dp) * h,
                0.5f,
            )
        }

        // Redmi Pad Pro Portrait (800x1280dp / 640x1024dp): single-pane shell & single-pane player
        for ((w, h) in listOf(800 to 1280, 640 to 1024)) {
            assertFalse(tabletUsesListDetail(w, h, enabled = true))
            val info = meloXWindowInfoForSize(w, h)
            assertEquals(MeloXDeviceProfile.Tablet, info.deviceProfile)
            assertFalse(info.supportsPlayerTwoPane)
        }

        // Redmi Pad Pro 50/50 Split-Screen (~630x800dp / ~500x640dp) & Freeform boundary (839dp vs 840dp)
        assertFalse(tabletUsesListDetail(630, 800, enabled = true))
        assertFalse(tabletUsesListDetail(500, 640, enabled = true))
        assertFalse(tabletUsesListDetail(839, 600, enabled = true))
        assertTrue(tabletUsesListDetail(840, 420, enabled = true))
        assertFalse(tabletUsesListDetail(840, 419, enabled = true))
    }

    @Test
    fun libraryPaneBackStackPreservesDetailHierarchyAcrossRotation() {
        val stack = mutableListOf<SonifyLibraryRoute>(SonifyLibraryRoute.Hub)
        val artist = SonifyLibraryRoute.Artist(SonifyArtistTarget("周杰伦"))
        val album = SonifyLibraryRoute.Album(SonifyAlbumTarget("叶惠美", "周杰伦", null))

        // Landscape split: open artist from left pane, then nested album from right detail pane
        stack.pushLibraryRoute(artist, split = true, fromDetail = false)
        stack.pushLibraryRoute(album, split = true, fromDetail = true)
        assertEquals(0, stack.tabletPrimaryIndex())
        assertEquals(listOf(SonifyLibraryRoute.Hub, artist, album), stack)

        // Pop album in portrait (single-pane after rotation) returns to artist, then hub
        stack.popLibraryRoute(split = false, fromDetail = true)
        assertEquals(listOf(SonifyLibraryRoute.Hub, artist), stack)
        stack.popLibraryRoute(split = false, fromDetail = true)
        assertEquals(listOf(SonifyLibraryRoute.Hub), stack)
    }
}
