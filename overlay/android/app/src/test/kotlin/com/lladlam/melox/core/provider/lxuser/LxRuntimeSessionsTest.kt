package com.lladlam.melox.core.provider.lxuser

import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class LxRuntimeSessionsTest {
    private class Runtime : AutoCloseable {
        val closes = AtomicInteger()
        override fun close() { closes.incrementAndGet() }
    }
    private val registry = LxRuntimeSessions<Runtime> { it.closes.get() == 0 }

    @Test fun anotherSourceCanInitializeWhileTheFirstIsStillLoading() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val first = pool.submit<Runtime> {
                registry.get("first", ::Runtime) {
                    entered.countDown()
                    check(release.await(3, TimeUnit.SECONDS))
                }
            }
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            val second = pool.submit<Runtime> { registry.get("second", ::Runtime) {} }
            assertNotNull(second.get(1, TimeUnit.SECONDS))
            release.countDown()
            assertNotNull(first.get(3, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            pool.shutdownNow()
            registry.evictAll()
        }
    }

    @Test fun evictionClosesPartialRuntimeAndPreventsItReplacingFreshSession() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val old = Runtime()
        val pool = Executors.newSingleThreadExecutor()
        try {
            val loading = pool.submit<Runtime> {
                registry.get("same", { old }) {
                    entered.countDown()
                    check(release.await(3, TimeUnit.SECONDS))
                }
            }
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            registry.evict("same")
            assertEquals(1, old.closes.get())
            val replacement = registry.get("same", ::Runtime) {}
            release.countDown()
            assertThrows(ExecutionException::class.java) { loading.get(3, TimeUnit.SECONDS) }
            assertSame(replacement, registry.get("same", { error("Must reuse") }) {})
            assertEquals(1, old.closes.get())
        } finally {
            release.countDown()
            pool.shutdownNow()
            registry.evictAll()
        }
    }

    @Test fun failedInitializationReleasesTheSlotForTheNextAttempt() {
        val bad = Runtime()
        assertThrows(IllegalArgumentException::class.java) {
            registry.get("unstable", { bad }) { throw IllegalArgumentException("synthetic") }
        }
        assertEquals(1, bad.closes.get())
        assertNotSame(bad, registry.get("unstable", ::Runtime) {})
        registry.evictAll()
    }

    @Test fun withdrawnAdmissionDoesNotConstructOrLoadScript() {
        val attempts = AtomicInteger()
        assertThrows(IllegalStateException::class.java) {
            registry.get("blocked", { attempts.incrementAndGet(); Runtime() }, { false }) {}
        }
        assertEquals(0, attempts.get())
    }

    @Test fun revokedDuringLoadClosesContextInsteadOfPublishingIt() {
        val current = java.util.concurrent.atomic.AtomicBoolean(true)
        val old = Runtime()
        assertThrows(IllegalStateException::class.java) {
            registry.get("revoked", { old }, current::get) { current.set(false) }
        }
        assertEquals(1, old.closes.get())
        assertNotSame(old, registry.get("revoked", ::Runtime) {})
        registry.evictAll()
    }
}
