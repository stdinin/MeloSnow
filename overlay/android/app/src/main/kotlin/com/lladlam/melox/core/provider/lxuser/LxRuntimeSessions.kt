package com.lladlam.melox.core.provider.lxuser

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

/** Serializes admission for one script without holding a global lock during initialization. */
internal class LxRuntimeSessions<T : AutoCloseable>(
    private val reusable: (T) -> Boolean,
) {
    private class Slot<T> {
        val ready = CompletableFuture<T>()
        var runtime: T? = null
    }

    private val lock = Any()
    private val sessions = mutableMapOf<String, Slot<T>>()

    fun get(id: String, create: () -> T, isCurrent: () -> Boolean = { true }, load: (T) -> Unit): T {
        if (!isCurrent()) throw retired()
        val candidate = Slot<T>()
        val slot = synchronized(lock) {
            val existing = sessions[id]
            if (existing != null && (!existing.ready.isDone || existing.runtime?.let(reusable) == true)) {
                existing
            } else candidate.also { sessions[id] = it }
        }
        if (slot !== candidate) {
            val runtime = await(slot.ready)
            if (!isCurrent()) throw retired()
            return runtime
        }

        try {
            val runtime = create()
            val attached = synchronized(lock) {
                if (sessions[id] === slot) {
                    slot.runtime = runtime
                    true
                } else false
            }
            if (!attached) {
                runtime.close()
                throw retired()
            }
            if (!isCurrent()) throw retired()
            load(runtime)
            if (!isCurrent()) throw retired()
            synchronized(lock) {
                if (sessions[id] !== slot) throw retired()
                slot.ready.complete(runtime)
            }
            return runtime
        } catch (error: Throwable) {
            val unfinished = synchronized(lock) {
                if (sessions[id] === slot) sessions.remove(id)
                slot.ready.completeExceptionally(error)
                slot.runtime.also { slot.runtime = null }
            }
            unfinished?.close()
            throw error
        }
    }

    fun evict(id: String) {
        val slot = synchronized(lock) { sessions.remove(id) }
        slot?.let(::close)
    }

    fun evictAll() {
        val slots = synchronized(lock) { sessions.values.toList().also { sessions.clear() } }
        slots.forEach(::close)
    }

    private fun close(slot: Slot<T>) {
        val runtime = synchronized(lock) {
            slot.ready.completeExceptionally(retired())
            slot.runtime.also { slot.runtime = null }
        }
        runtime?.close()
    }

    private fun await(ready: CompletableFuture<T>): T = try {
        ready.get()
    } catch (error: InterruptedException) {
        Thread.currentThread().interrupt()
        throw error
    } catch (error: ExecutionException) {
        throw error.cause ?: error
    }

    private fun retired() = IllegalStateException("LX runtime session was evicted")
}
