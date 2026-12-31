package com.lladlam.melox.playback

import org.junit.Assert.*
import org.junit.Test

class LxStreamRecoveryTest {
    private val queueEntry = "melox://song/1?entryId=first"
    private val jiexiang = LxOpenedStream("jiexiang", "https://media.invalid/v1.wav")
    private val refreshed = jiexiang.copy(url = "https://media.invalid/v2.wav")

    @Test fun refreshesOnceBeforeSkippingTheScriptEvenIfItRotatesItsUrl() {
        val state = LxStreamRecovery()
        assertTrue(open(state, queueEntry, jiexiang))
        assertEquals(LxStreamRecovery.Decision.Retry, state.fail(queueEntry))
        val refresh = state.plan(queueEntry)
        assertTrue(refresh.allowsScript(jiexiang.scriptId))
        assertFalse(refresh.allowsUrl(jiexiang.url))
        assertTrue(refresh.allowsUrl(refreshed.url))

        assertTrue(open(state, queueEntry, refreshed))
        assertEquals(LxStreamRecovery.Decision.Retry, state.fail(queueEntry))
        val fallback = state.plan(queueEntry)
        assertFalse(fallback.allowsScript(jiexiang.scriptId))
        assertTrue(fallback.allowsScript("backup"))
        assertFalse(fallback.allowsUrl(refreshed.url))
        assertFalse(fallback.allowsUrl(jiexiang.url))
        assertTrue(open(state, queueEntry, LxOpenedStream("backup", "https://media.invalid/backup.wav")))
        assertEquals(LxStreamRecovery.Decision.Exhausted, state.fail(queueEntry))
    }

    @Test fun waitsForNewResolutionAndRejectsLatePublicationFromThePreviousAttempt() {
        val state = LxStreamRecovery()
        val original = state.begin(queueEntry)
        assertEquals(LxStreamRecovery.Lookup.Pending, state.lookup(queueEntry))
        assertEquals(LxStreamRecovery.Decision.Unrelated, state.fail(queueEntry))
        assertTrue(state.opened(original, jiexiang))
        state.finish(original)
        assertEquals(LxStreamRecovery.Lookup.Idle, state.lookup(queueEntry))

        assertEquals(LxStreamRecovery.Decision.Retry, state.fail(queueEntry))
        assertFalse(state.opened(original, jiexiang))
        assertEquals(LxStreamRecovery.Decision.Wait, state.fail(queueEntry))
        assertTrue(open(state, queueEntry, refreshed))
    }

    @Test fun keepsDuplicateSongsAndDisappearingQueueEntriesIndependent() {
        val state = LxStreamRecovery()
        val duplicate = "melox://song/1?entryId=second"
        open(state, queueEntry, jiexiang)
        assertTrue(state.isLxLink(queueEntry))
        assertTrue(state.isLxLink(jiexiang.url))
        assertFalse(state.isLxLink(duplicate))
        state.fail(queueEntry)
        val pending = state.begin(queueEntry)
        assertEquals(LxRecoveryPlan.Initial, state.plan(duplicate))
        open(state, duplicate, jiexiang)
        state.leave(queueEntry)
        assertFalse(state.opened(pending, refreshed))
        state.finish(pending)
        assertEquals(LxRecoveryPlan.Initial, state.plan(queueEntry))
        assertEquals(LxStreamRecovery.Decision.Retry, state.fail(duplicate))
    }

    @Test fun overlappingLookupsDoNotExtendTheWatchdogDeadline() {
        var time = 0L
        val state = LxStreamRecovery { time }
        val first = state.begin(queueEntry)
        time += LX_RESOLUTION_GRACE_MS - 1
        val other = state.begin(queueEntry)
        assertEquals(LxStreamRecovery.Lookup.Pending, state.lookup(queueEntry))
        time++
        assertEquals(LxStreamRecovery.Lookup.TimedOut, state.lookup(queueEntry))
        state.finish(first)
        assertEquals(LxStreamRecovery.Lookup.TimedOut, state.lookup(queueEntry))
        state.finish(other)
        assertEquals(LxStreamRecovery.Lookup.Idle, state.lookup(queueEntry))
    }

    @Test fun preservesBudgetAfterSwitchingFromScriptToNativePlayback() {
        val state = LxStreamRecovery()
        open(state, queueEntry, jiexiang)
        state.fail(queueEntry)
        open(state, queueEntry, null)
        assertFalse(state.isLxLink(queueEntry))
        assertEquals(LxStreamRecovery.Decision.Retry, state.fail(queueEntry))
        open(state, queueEntry, null)
        assertEquals(LxStreamRecovery.Decision.Exhausted, state.fail(queueEntry))
    }
    @Test fun lateInitialLookupCannotPublishOrConsumeTheNextVisitDeadline() {
        var time = 0L
        val state = LxStreamRecovery { time }
        val previous = state.begin(queueEntry)
        time = LX_RESOLUTION_GRACE_MS - 1
        state.leave(queueEntry)
        val next = state.begin(queueEntry)
        assertEquals(LxRecoveryPlan.Initial, next.plan)
        assertFalse(state.opened(previous, jiexiang))
        assertFalse(state.isLxLink(queueEntry))
        state.finish(previous)
        time++
        assertEquals(LxStreamRecovery.Lookup.Pending, state.lookup(queueEntry))
        assertTrue(state.opened(next, refreshed))
        assertFalse(state.isLxLink(jiexiang.url))
        assertTrue(state.isLxLink(refreshed.url))
        state.finish(next)
        assertEquals(LxStreamRecovery.Lookup.Idle, state.lookup(queueEntry))
    }

    @Test fun nonLxLookupLeavesGenericBufferingRecoveryAvailable() {
        val state = LxStreamRecovery()
        val pending = state.begin(queueEntry, watchTimeout = false)
        assertEquals(LxStreamRecovery.Lookup.Idle, state.lookup(queueEntry))
        assertTrue(state.opened(pending, null))
        state.finish(pending)
        assertEquals(LxStreamRecovery.Decision.Unrelated, state.fail(queueEntry))
    }

    @Test fun lateLinkGetsAFullStreamWindowAndRepeatedResolutionCannotExtendIt() {
        var time = 0L
        val state = LxStreamRecovery { time }
        val resolution = state.begin(queueEntry)
        time = 10_888
        assertTrue(state.opened(resolution, jiexiang))
        state.finish(resolution)

        time = 14_210
        assertEquals(LxStreamRecovery.Decision.Wait, state.bufferingTimedOut(queueEntry, 12_000))
        assertTrue(open(state, queueEntry, jiexiang))
        time = 22_887
        assertEquals(LxStreamRecovery.Decision.Wait, state.bufferingTimedOut(queueEntry, 12_000))
        time++
        assertEquals(LxStreamRecovery.Decision.Retry, state.bufferingTimedOut(queueEntry, 12_000))
    }

    @Test fun stalledResolutionRemainsBoundedAndAnExplicitMediaErrorCanRecoverImmediately() {
        var time = 0L
        val state = LxStreamRecovery { time }
        val resolution = state.begin(queueEntry)
        time = LX_RESOLUTION_GRACE_MS - 1
        assertEquals(LxStreamRecovery.Decision.Wait, state.bufferingTimedOut(queueEntry, 12_000))
        time++
        assertEquals(LxStreamRecovery.Decision.Exhausted, state.bufferingTimedOut(queueEntry, 12_000))
        state.finish(resolution)

        assertTrue(open(state, queueEntry, jiexiang))
        assertEquals(LxStreamRecovery.Decision.Retry, state.fail(queueEntry))
    }

    @Test fun firstRefreshPrefersTheSuccessfulScriptOnlyForItsOwnPlatform() {
        val state = LxStreamRecovery()
        val original = jiexiang.copy(sourceCode = "wy")
        assertTrue(open(state, queueEntry, original))
        assertEquals(LxStreamRecovery.Decision.Retry, state.fail(queueEntry))
        val refresh = state.plan(queueEntry)
        assertEquals(original.scriptId, refresh.preferredRefreshScript("wy"))
        assertNull(refresh.preferredRefreshScript("kw"))
        assertFalse(refresh.allowsUrl(original.url))

        assertTrue(open(state, queueEntry, original.copy(url = refreshed.url)))
        assertEquals(LxStreamRecovery.Decision.Retry, state.fail(queueEntry))
        val fallback = state.plan(queueEntry)
        assertNull(fallback.preferredRefreshScript("wy"))
        assertFalse(fallback.allowsScript(original.scriptId))
    }

    private fun open(state: LxStreamRecovery, uri: String, stream: LxOpenedStream?): Boolean {
        val resolution = state.begin(uri)
        return try {
            state.opened(resolution, stream)
        } finally {
            state.finish(resolution)
        }
    }

    @Test fun resolutionTimeoutCanRetryOnceBeforeAnyLinkIsOpened() {
        val recovery = LxStreamRecovery()
        val uri = "melox://track/migu/test"
        assertEquals(LxStreamRecovery.Decision.Retry, recovery.retryResolutionTimeout(uri))
        assertEquals(LxRecoveryPlan.Initial, recovery.plan(uri))
        val resolving = recovery.begin(uri)
        recovery.opened(resolving, LxOpenedStream("script", "https://example.test/audio", "mg"))
        recovery.finish(resolving)
        assertEquals(LxStreamRecovery.Decision.Exhausted, recovery.retryResolutionTimeout(uri))
        assertEquals(LxStreamRecovery.Decision.Retry, recovery.fail(uri))
        recovery.leave(uri)
        assertEquals(LxStreamRecovery.Decision.Retry, recovery.retryResolutionTimeout(uri))
    }
}
