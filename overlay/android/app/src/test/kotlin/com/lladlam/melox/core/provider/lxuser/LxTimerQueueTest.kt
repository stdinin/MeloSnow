package com.lladlam.melox.core.provider.lxuser

import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class LxTimerQueueTest {
    @Test fun sortsByDeadlineAndUsesRegistrationOrderForEqualDeadlines() {
        var now = 0L
        val queue = LxTimerQueue<String>({ now })
        val late = queue.schedule(20, "late")!!
        val first = queue.schedule(10, "first")!!
        now += TimeUnit.MILLISECONDS.toNanos(5)
        val second = queue.schedule(5, "second")!!
        assertTrue(queue.readyIds().isEmpty())
        now += TimeUnit.MILLISECONDS.toNanos(20)
        assertEquals(listOf(first, second, late), queue.readyIds())
    }

    @Test fun hugeDelayAndMonotonicWrapDoNotFireBeforeTheirDeadline() {
        var now = Long.MAX_VALUE - 10
        val queue = LxTimerQueue<String>({ now })
        queue.schedule(Long.MAX_VALUE, "far future")
        val immediate = queue.schedule(-1, "now")!!
        val short = queue.schedule(1, "later")!!
        assertEquals(listOf(immediate), queue.readyIds())
        assertEquals("now", queue.remove(immediate))
        now = Long.MIN_VALUE + TimeUnit.MILLISECONDS.toNanos(2)
        assertEquals(listOf(short), queue.readyIds())
    }

    @Test fun cancellationAndCapacityReleaseDoNotDispatchRetiredCallbacks() {
        val queue = LxTimerQueue<String>({ 0L }, maxPending = 2)
        val first = queue.schedule(0, "first")!!
        val retired = queue.schedule(0, "retired")!!
        assertNull(queue.schedule(0, "overflow"))
        val snapshot = queue.readyIds()
        assertEquals("first", queue.remove(first))
        assertEquals("retired", queue.remove(retired))
        val fresh = queue.schedule(0, "fresh")!!
        assertNull(queue.remove(snapshot.last()))
        assertEquals(listOf(fresh), queue.readyIds())
        queue.clear()
        assertFalse(queue.isNotEmpty())
    }
}
