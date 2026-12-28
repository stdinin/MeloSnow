package com.lladlam.melox.core.provider.lxuser

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Bound queued closures (which hold JS callbacks and prepared request bodies) across all runtimes. */
internal class LxHttpWorkPool(
    workers: Int = 4,
    backlog: Int = 64,
) : AutoCloseable {
    private val executor = ThreadPoolExecutor(
        workers, workers, 0L, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(backlog),
        { runnable -> Thread(runnable, "melox-lx-http").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy(),
    )

    fun submit(task: Runnable): Boolean = try {
        executor.execute(task)
        true
    } catch (_: RejectedExecutionException) {
        false
    }

    /** Remove unstarted work immediately; an already running task uses its own cancellation token. */
    fun remove(task: Runnable): Boolean = executor.remove(task)

    override fun close() { executor.shutdownNow() }
}
