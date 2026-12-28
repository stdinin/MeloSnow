package com.lladlam.melox.core.provider.lxuser

import org.junit.Assert.*
import org.junit.Test

class LxPlaybackProbeTest {
    @Test fun probeIncludesMiguAndPreservesAnAuthorizedEmptyResult() {
        assertEquals(listOf("mg"), probeLxPlaybackPlatforms({ true }) { { code -> code == "mg" } })
        assertEquals(emptyList<String>(), probeLxPlaybackPlatforms({ true }) { { false } })
    }

    @Test fun probeSkipsUnapprovedStartupAndDiscardsRevokedResults() {
        assertNull(probeLxPlaybackPlatforms({ false }) { error("Unauthorized startup") })
        var current = true
        assertNull(probeLxPlaybackPlatforms({ current }) {
            current = false
            { true }
        })
    }
}
