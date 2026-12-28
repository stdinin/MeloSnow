package com.lladlam.melox.ui.layout

import org.junit.Assert.*
import org.junit.Test

/**
 * Exhaustive responsive layout & multi-column grid tests for Xiaomi 13 and Redmi Pad Pro across
 * portrait, landscape, 50/50 split-screen, freeform boundaries, and system font scaling.
 */
class MeloSnowTabletGridPolicyTest {

    @Test
    fun xiaomi13PortraitAndLandscapeKeepOriginalSingleColumnExperience() {
        // Xiaomi 13 portrait (393x873dp)
        val portrait = meloXWindowInfoForSize(393, 873)
        assertEquals(MeloXDeviceProfile.Phone, portrait.deviceProfile)
        assertFalse(MeloSnowTabletGridPolicy.usesListDetail(393f, 873f, enabled = true))
        assertEquals(1, MeloSnowTabletGridPolicy.libraryCollectionColumns(393, 1.0f, portrait.deviceProfile))
        assertEquals(1, MeloSnowTabletGridPolicy.librarySongColumns(393, inSplitPane = false, 1.0f, portrait.deviceProfile))

        // Xiaomi 13 portrait with large accessibility font scale (1.3x)
        assertEquals(1, MeloSnowTabletGridPolicy.libraryCollectionColumns(393, 1.3f, portrait.deviceProfile))
        assertEquals(1, MeloSnowTabletGridPolicy.librarySongColumns(393, inSplitPane = false, 1.3f, portrait.deviceProfile))

        // Xiaomi 13 landscape (873x393dp): stays single-pane, songs stay 1-column
        val landscape = meloXWindowInfoForSize(873, 393)
        assertEquals(MeloXDeviceProfile.Phone, landscape.deviceProfile)
        assertFalse(MeloSnowTabletGridPolicy.usesListDetail(873f, 393f, enabled = true))
        assertEquals(1, MeloSnowTabletGridPolicy.librarySongColumns(873, inSplitPane = false, 1.0f, landscape.deviceProfile))
        assertTrue(MeloSnowTabletGridPolicy.libraryCollectionColumns(873, 1.0f, landscape.deviceProfile) <= 2)
    }

    @Test
    fun redmiPadProUsesMultiColumnGridsInPortraitLandscapeAndSplitScreen() {
        // Redmi Pad Pro portrait (800x1280dp): 3-col album/artist grid + 2-col songs
        val portrait800 = meloXWindowInfoForSize(800, 1280)
        assertEquals(MeloXDeviceProfile.Tablet, portrait800.deviceProfile)
        assertFalse(MeloSnowTabletGridPolicy.usesListDetail(800f, 1280f, enabled = true))
        assertEquals(3, MeloSnowTabletGridPolicy.libraryCollectionColumns(800, 1.0f, portrait800.deviceProfile))
        assertEquals(2, MeloSnowTabletGridPolicy.librarySongColumns(800, inSplitPane = false, 1.0f, portrait800.deviceProfile))

        // Redmi Pad Pro portrait at higher HyperOS display zoom (640x1024dp): 2-col covers + 2-col songs
        val portrait640 = meloXWindowInfoForSize(640, 1024)
        assertEquals(2, MeloSnowTabletGridPolicy.libraryCollectionColumns(640, 1.0f, portrait640.deviceProfile))
        assertEquals(2, MeloSnowTabletGridPolicy.librarySongColumns(640, inSplitPane = false, 1.0f, portrait640.deviceProfile))

        // Redmi Pad Pro landscape split-pane (1280x800dp, left pane 640dp minus 80dp side rail = 560dp):
        // Left pane uses 2-col album/artist cards and 1-col readable songs alongside right detail pane
        assertTrue(MeloSnowTabletGridPolicy.usesListDetail(1280f, 800f, enabled = true))
        assertEquals(2, MeloSnowTabletGridPolicy.libraryCollectionColumns(560, 1.0f, MeloXDeviceProfile.Tablet))
        assertEquals(1, MeloSnowTabletGridPolicy.librarySongColumns(560, inSplitPane = true, 1.0f, MeloXDeviceProfile.Tablet))

        // Redmi Pad Pro landscape full-width (1280x800dp, split disabled): 4-col covers + 2-col songs
        assertFalse(MeloSnowTabletGridPolicy.usesListDetail(1280f, 800f, enabled = false))
        assertEquals(4, MeloSnowTabletGridPolicy.libraryCollectionColumns(1280, 1.0f, MeloXDeviceProfile.Tablet))
        assertEquals(2, MeloSnowTabletGridPolicy.librarySongColumns(1280, inSplitPane = false, 1.0f, MeloXDeviceProfile.Tablet))

        // Redmi Pad Pro 50/50 multi-window split-screen (~630x800dp and ~500x640dp)
        assertFalse(MeloSnowTabletGridPolicy.usesListDetail(630f, 800f, enabled = true))
        assertEquals(2, MeloSnowTabletGridPolicy.libraryCollectionColumns(630, 1.0f, MeloXDeviceProfile.Tablet))
        assertEquals(1, MeloSnowTabletGridPolicy.libraryCollectionColumns(500, 1.0f, MeloXDeviceProfile.Tablet))
        assertEquals(1, MeloSnowTabletGridPolicy.librarySongColumns(500, inSplitPane = false, 1.0f, MeloXDeviceProfile.Tablet))
    }

    @Test
    fun largeSystemFontScaleDegradesGridColumnsGracefullyToPreventClipping() {
        // At 1.5x font scale on 800dp portrait tablet, songs fall back to 1 column and covers drop from 3 -> 2
        assertEquals(2, MeloSnowTabletGridPolicy.libraryCollectionColumns(800, 1.5f, MeloXDeviceProfile.Tablet))
        assertEquals(1, MeloSnowTabletGridPolicy.librarySongColumns(800, inSplitPane = false, 1.5f, MeloXDeviceProfile.Tablet))

        // At 1.5x font scale inside 560dp split-pane, covers drop from 2 -> 1 so titles remain legible
        assertEquals(1, MeloSnowTabletGridPolicy.libraryCollectionColumns(560, 1.5f, MeloXDeviceProfile.Tablet))
    }

    @Test
    fun subDpBoundaryRoundingMatchesRememberMeloXWindowInfo() {
        // 839.7dp rounds to 840dp (Expanded), preventing 1px disagreement between chrome and list-detail host
        assertTrue(MeloSnowTabletGridPolicy.usesListDetail(839.7f, 600f, enabled = true))
        assertFalse(MeloSnowTabletGridPolicy.usesListDetail(839.4f, 600f, enabled = true))
        assertTrue(MeloSnowTabletGridPolicy.usesListDetail(1024f, 419.6f, enabled = true))
        assertFalse(MeloSnowTabletGridPolicy.usesListDetail(1024f, 419.4f, enabled = true))
    }
}
