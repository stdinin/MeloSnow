package com.lladlam.melox.core.provider.lxuser

import org.junit.Assert.*
import org.junit.Test

class LxHttpCancellationTest {
    @Test fun abortBeforeWorkerAttachesPreventsStarting() {
        val cancellation = LxHttpCancellation()
        cancellation.cancel()
        assertFalse(cancellation.attach { error("No call is attached") })
        assertTrue(cancellation.cancelled)
    }

    @Test fun abortCancelsAttachedCallExactlyOnce() {
        val cancellation = LxHttpCancellation()
        var calls = 0
        assertTrue(cancellation.attach { calls++ })
        cancellation.cancel()
        cancellation.cancel()
        assertEquals(1, calls)
    }

    @Test fun completedCallIsReleasedButItsQueuedCallbackCanStillBeSuppressed() {
        val cancellation = LxHttpCancellation()
        assertTrue(cancellation.attach { error("Finished call must be released") })
        cancellation.detach()
        assertFalse(cancellation.cancelled)
        cancellation.cancel()
        assertTrue(cancellation.cancelled)
    }
}
