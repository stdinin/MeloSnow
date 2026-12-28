package com.lladlam.melox.core.provider.lxuser

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class LxHttpWorkPoolTest {
    @Test fun saturationRejectsWithoutRunningOnCallerAndAbortFreesQueueSlot() {
        val running = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val cancelledExecutions = AtomicInteger()
        LxHttpWorkPool(workers = 1, backlog = 1).use { pool ->
            try {
                assertTrue(pool.submit(Runnable { running.countDown(); release.await(3, TimeUnit.SECONDS) }))
                assertTrue(running.await(2, TimeUnit.SECONDS))
                val aborted = Runnable { cancelledExecutions.incrementAndGet() }
                assertTrue(pool.submit(aborted))
                assertFalse(pool.submit(Runnable { cancelledExecutions.incrementAndGet() }))
                assertTrue(pool.remove(aborted))
                assertFalse(pool.remove(aborted))
                assertTrue(pool.submit(Runnable { finished.countDown() }))
                release.countDown()
                assertTrue(finished.await(2, TimeUnit.SECONDS))
                assertEquals(0, cancelledExecutions.get())
            } finally {
                release.countDown()
            }
        }
    }

    @Test fun closedPoolRejectsInsteadOfLeavingOutstandingWork() {
        val pool = LxHttpWorkPool(1, 1)
        pool.close()
        assertFalse(pool.submit(Runnable { error("not executed") }))
    }
}
