package com.lladlam.melox.core.provider.lxuser

import java.util.concurrent.TimeUnit

/** Owner-thread timer registry. Relative monotonic time avoids wall-clock jumps and deadline overflow. */
internal class LxTimerQueue<T>(
    private val clockNanos: () -> Long = System::nanoTime,
    private val maxPending: Int = 1024,
) {
    private data class Entry<T>(val started: Long, val delay: Long, val callback: T)

    private val entries = linkedMapOf<Int, Entry<T>>()
    private var nextId = 1

    fun schedule(delayMs: Long, callback: T): Int? {
        if (entries.size >= maxPending) return null
        // Reserve zero for failure; never replace a still-live handle on wraparound.
        while (nextId in entries) advance()
        val id = nextId
        advance()
        entries[id] = Entry(clockNanos(), TimeUnit.MILLISECONDS.toNanos(delayMs.coerceAtLeast(0L)), callback)
        return id
    }

    private fun advance() { nextId = if (nextId == Int.MAX_VALUE) 1 else nextId + 1 }

    /** Snapshot ready handles; callbacks may cancel another handle or schedule a new one. */
    fun readyIds(): List<Int> {
        val now = clockNanos()
        return entries.entries.mapNotNull { (id, entry) ->
            val elapsed = now - entry.started
            if (elapsed >= entry.delay) id to (entry.delay - elapsed) else null
        }.sortedBy { it.second }.map { it.first }
    }

    fun remove(id: Int): T? = entries.remove(id)?.callback
    fun isNotEmpty(): Boolean = entries.isNotEmpty()
    fun clear() = entries.clear()
}
