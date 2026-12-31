package com.lladlam.melox.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class StartupBufferProgressTest {
    private val uri = "melox://song/1?entryId=first"
    private val recovery = LxStreamRecovery { 0L }

    @Test fun smallIncrementsAccumulateAndSeekRestartsObservation() {
        val backup = open()
        val monitor = StartupBufferProgress()
        assertEquals(0L, monitor.observe(backup, 1000L, 0L))
        assertEquals(1000L, monitor.observe(backup, 2000L, 100L))
        assertEquals(0L, monitor.observe(backup, 3000L, 200L))
        assertEquals(3000L, monitor.observe(backup, 6000L, 200L))
        monitor.reset()
        assertEquals(0L, monitor.observe(backup, 6400L, 200L))
        assertEquals(0L, monitor.observe(backup, 7000L, 0L))
    }

    @Test fun resolutionCanWarmWithoutMutatingCurrentLinkAndCannotSwitchAfterLeaving() {
        val backup = open()
        assertSame(backup, open())
        assertEquals(LxRecoveryPlan.Initial, recovery.plan(uri))
        recovery.leave(uri)

        val nextVisit = open()
        assertNotSame(backup, nextVisit)
        assertEquals(LxStreamRecovery.Decision.Wait, recovery.useBackup(uri, backup))
        assertEquals(LxRecoveryPlan.Initial, recovery.plan(uri))
        assertEquals(LxStreamRecovery.Decision.Retry, recovery.useBackup(uri, nextVisit))
        assertEquals(nextVisit.plan, recovery.plan(uri))
        assertEquals(LxStreamRecovery.Decision.Wait, recovery.useBackup(uri, nextVisit))
    }

    @Test fun cannotSwitchWhileASeekIsStillResolvingTheActiveLink() {
        val backup = open()
        val seek = recovery.begin(uri)
        assertEquals(LxStreamRecovery.Decision.Wait, recovery.useBackup(uri, backup))
        recovery.finish(seek)
        assertEquals(LxStreamRecovery.Decision.Retry, recovery.useBackup(uri, backup))
    }

    private fun open(): LxStreamRecovery.Backup {
        val resolution = recovery.begin(uri)
        check(recovery.opened(resolution, LxOpenedStream("fixture", "https://example.invalid/a.mp3")))
        recovery.finish(resolution)
        return requireNotNull(recovery.backup(uri))
    }
}
