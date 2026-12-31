package com.lladlam.melox.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioOffloadStartupGuardTest {
    @Test fun waitsOnlyWhileBufferedOffloadCannotStart() {
        val guard = AudioOffloadStartupGuard()
        assertFalse(guard.shouldBypass(0, waitingForOffload = true))
        assertFalse(guard.shouldBypass(1_999, waitingForOffload = true))
        assertTrue(guard.shouldBypass(2_000, waitingForOffload = true))
    }

    @Test fun aSeekOrLossOfPlayableBufferRestartsTheWait() {
        val guard = AudioOffloadStartupGuard()
        assertFalse(guard.shouldBypass(0, waitingForOffload = true))
        guard.reset()
        assertFalse(guard.shouldBypass(3_000, waitingForOffload = true))
        assertFalse(guard.shouldBypass(6_000, waitingForOffload = false))
        assertFalse(guard.shouldBypass(8_000, waitingForOffload = true))
        assertTrue(guard.shouldBypass(10_000, waitingForOffload = true))
    }
}
