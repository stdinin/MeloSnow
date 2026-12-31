package com.lladlam.melox.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class LxCandidateSelectionTest {
    @Test fun fastPreferredCandidateDoesNotStartBackup() {
        val backupStarted = AtomicBoolean()
        val winner = firstLxCandidate(2, { 5_000L }) { index ->
            if (index == 1) backupStarted.set(true)
            "preferred"
        }
        assertEquals("preferred", winner)
        assertFalse(backupStarted.get())
    }

    @Test fun slowPreferredCandidateIsInterruptedWhenBackupWins() {
        val primaryStarted = CountDownLatch(1)
        val primaryInterrupted = AtomicBoolean()
        val winner = firstLxCandidate(2, { 5_000L }, headStartMs = 100L) { index ->
            if (index == 0) {
                primaryStarted.countDown()
                try {
                    CountDownLatch(1).await(5, TimeUnit.SECONDS)
                } catch (error: InterruptedException) {
                    primaryInterrupted.set(true)
                    throw error
                }
                null
            } else {
                assertTrue(primaryStarted.await(2, TimeUnit.SECONDS))
                "backup"
            }
        }
        assertEquals("backup", winner)
        assertTrue(primaryInterrupted.get())
    }

    @Test fun failedPrimaryAndBackupCanAdvanceToAnotherScript() {
        assertEquals("third", firstLxCandidate(3, { 5_000L }) { index ->
            "third".takeIf { index == 2 }
        })
    }
}
