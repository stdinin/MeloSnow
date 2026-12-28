package com.lladlam.melox.playback

import org.junit.Assert.*
import org.junit.Test

class LxStreamRecoveryTest {
    private val queueEntry = "melox://song/1?entryId=first"
    private val jiexiang = LxOpenedStream("jiexiang", "https://media.invalid/v1.wav")
    private val refreshed = jiexiang.copy(url = "https://media.invalid/v2.wav")

    @Test fun refreshesOnceBeforeSkippingTheScriptEvenIfItRotatesItsUrl() {
        val state = LxStreamRecovery()
        assertTrue(state.opened(queueEntry, LxRecoveryPlan.Initial, jiexiang))
        assertEquals(LxStreamRecovery.Decision.Retry, state.fail(queueEntry))
        val refresh = state.plan(queueEntry)
        assertTrue(refresh.allowsScript(jiexiang.scriptId))
        assertFalse(refresh.allowsUrl(jiexiang.url))
        assertTrue(refresh.allowsUrl(refreshed.url))

        assertTrue(state.opened(queueEntry, refresh, refreshed))
        assertEquals(LxStreamRecovery.Decision.Retry, state.fail(queueEntry))
        val fallback = state.plan(queueEntry)
        assertFalse(fallback.allowsScript(jiexiang.scriptId))
        assertTrue(fallback.allowsScript("backup"))
        assertFalse(fallback.allowsUrl(refreshed.url))
        assertFalse(fallback.allowsUrl(jiexiang.url))
        assertTrue(state.opened(queueEntry, fallback, LxOpenedStream("backup", "https://media.invalid/backup.wav")))
        assertEquals(LxStreamRecovery.Decision.Exhausted, state.fail(queueEntry))
    }

    @Test fun waitsForNewResolutionAndRejectsLatePublicationFromThePreviousAttempt() {
        val state = LxStreamRecovery()
        val original = state.begin(queueEntry)
        assertEquals(LxStreamRecovery.Lookup.Pending, state.lookup(queueEntry))
        assertEquals(LxStreamRecovery.Decision.Unrelated, state.fail(queueEntry))
        assertTrue(state.opened(queueEntry, original, jiexiang))
        state.finish(queueEntry)
        assertEquals(LxStreamRecovery.Lookup.Idle, state.lookup(queueEntry))

        assertEquals(LxStreamRecovery.Decision.Retry, state.fail(queueEntry))
        assertFalse(state.opened(queueEntry, original, jiexiang))
        assertEquals(LxStreamRecovery.Decision.Wait, state.fail(queueEntry))
        assertTrue(state.opened(queueEntry, state.plan(queueEntry), refreshed))
    }

    @Test fun keepsDuplicateSongsAndDisappearingQueueEntriesIndependent() {
        val state = LxStreamRecovery()
        val duplicate = "melox://song/1?entryId=second"
        state.opened(queueEntry, LxRecoveryPlan.Initial, jiexiang)
        assertTrue(state.isLxLink(queueEntry))
        assertTrue(state.isLxLink(jiexiang.url))
        assertFalse(state.isLxLink(duplicate))
        state.fail(queueEntry)
        val pending = state.begin(queueEntry)
        assertEquals(LxRecoveryPlan.Initial, state.plan(duplicate))
        state.opened(duplicate, LxRecoveryPlan.Initial, jiexiang)
        state.leave(queueEntry)
        assertFalse(state.opened(queueEntry, pending, refreshed))
        state.finish(queueEntry)
        assertEquals(LxRecoveryPlan.Initial, state.plan(queueEntry))
        assertEquals(LxStreamRecovery.Decision.Retry, state.fail(duplicate))
    }

    @Test fun overlappingLookupsDoNotExtendTheWatchdogDeadline() {
        var time = 0L
        val state = LxStreamRecovery { time }
        state.begin(queueEntry)
        time += LX_RESOLUTION_GRACE_MS - 1
        state.begin(queueEntry)
        assertEquals(LxStreamRecovery.Lookup.Pending, state.lookup(queueEntry))
        time++
        assertEquals(LxStreamRecovery.Lookup.TimedOut, state.lookup(queueEntry))
        state.finish(queueEntry)
        assertEquals(LxStreamRecovery.Lookup.TimedOut, state.lookup(queueEntry))
        state.finish(queueEntry)
        assertEquals(LxStreamRecovery.Lookup.Idle, state.lookup(queueEntry))
    }

    @Test fun preservesBudgetAfterSwitchingFromScriptToNativePlayback() {
        val state = LxStreamRecovery()
        state.opened(queueEntry, LxRecoveryPlan.Initial, jiexiang)
        state.fail(queueEntry)
        state.opened(queueEntry, state.plan(queueEntry), null)
        assertFalse(state.isLxLink(queueEntry))
        assertEquals(LxStreamRecovery.Decision.Retry, state.fail(queueEntry))
        state.opened(queueEntry, state.plan(queueEntry), null)
        assertEquals(LxStreamRecovery.Decision.Exhausted, state.fail(queueEntry))
    }
}
