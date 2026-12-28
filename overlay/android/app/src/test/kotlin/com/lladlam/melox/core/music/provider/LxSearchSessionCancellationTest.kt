package com.lladlam.melox.core.music.provider

import kotlinx.coroutines.*
import org.junit.Assert.assertTrue
import org.junit.Test

class LxSearchSessionCancellationTest {
    @Test fun reentrantSubmissionKeepsTheLatestJobCancellable() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val session = LxUnifiedSearchSession<String>(scope)
        var started = false
        var cancelled = false
        try {
            session.submit(block = { "first" }, onResult = {
                session.submit(block = {
                    started = true
                    try { awaitCancellation() } finally { cancelled = true }
                }, onResult = {})
            })
            assertTrue(started)
            session.cancel()
            assertTrue("The latest request must be cancelled, not the completed first request", cancelled)
        } finally {
            scope.cancel()
        }
    }
}
