package com.lladlam.melox.playback

/** A playback-only constraint. Downloads, analysis and other queue entries have their own resolution. */
internal data class LxRecoveryPlan(
    val attempts: Int = 0,
    val failedUrls: Set<String> = emptySet(),
    val failedScripts: Set<String> = emptySet(),
) {
    fun allowsScript(id: String): Boolean = attempts < Limit || id !in failedScripts

    fun allowsUrl(url: String): Boolean = url !in failedUrls

    fun next(stream: LxOpenedStream?): LxRecoveryPlan = copy(
        attempts = attempts + 1,
        failedUrls = stream?.let { failedUrls + it.url } ?: failedUrls,
        failedScripts = stream?.let { failedScripts + it.scriptId } ?: failedScripts,
    )

    companion object {
        const val Limit = 2
        val Initial = LxRecoveryPlan()
    }
}

internal data class LxOpenedStream(val scriptId: String, val url: String)

internal const val LX_RESOLUTION_GRACE_MS = 45_000L

internal class LxStreamRecovery(private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000L }) {
    private data class Entry(
        val plan: LxRecoveryPlan,
        val stream: LxOpenedStream? = null,
        val opened: Boolean = false,
    )

    private val entries = object : LinkedHashMap<String, Entry>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean = size > 64
    }
    class Resolution internal constructor(
        internal val uri: String,
        val plan: LxRecoveryPlan,
        internal val watchesTimeout: Boolean,
    )

    private class PendingResolution(val startedAt: Long) {
        val callers = mutableSetOf<Resolution>()
    }

    private val resolving = mutableMapOf<String, PendingResolution>()

    enum class Decision { Retry, Wait, Exhausted, Unrelated }
    enum class Lookup { Idle, Pending, TimedOut }

    @Synchronized fun begin(uri: String, watchTimeout: Boolean = true): Resolution {
        val pending = resolving.getOrPut(uri) { PendingResolution(elapsedMs()) }
        return Resolution(uri, plan(uri), watchTimeout).also { pending.callers.add(it) }
    }

    @Synchronized fun finish(resolution: Resolution) {
        val pending = resolving[resolution.uri] ?: return
        if (pending.callers.remove(resolution) && pending.callers.isEmpty()) resolving.remove(resolution.uri)
    }

    @Synchronized fun lookup(uri: String): Lookup {
        val current = resolving[uri] ?: return Lookup.Idle
        if (current.callers.none { it.watchesTimeout }) return Lookup.Idle
        return if (elapsedMs() - current.startedAt < LX_RESOLUTION_GRACE_MS) Lookup.Pending else Lookup.TimedOut
    }

    @Synchronized fun plan(uri: String): LxRecoveryPlan = entries[uri]?.plan ?: LxRecoveryPlan.Initial

    /** A loader from an earlier visit cannot publish even when both visits use the initial plan. */
    @Synchronized fun opened(resolution: Resolution, stream: LxOpenedStream?): Boolean {
        val uri = resolution.uri
        val plan = resolution.plan
        if (resolving[uri]?.callers?.contains(resolution) != true || plan != this.plan(uri)) return false
        if (stream == null && plan == LxRecoveryPlan.Initial) entries.remove(uri)
        else entries[uri] = Entry(plan, stream, opened = true)
        return true
    }

    @Synchronized fun isLxLink(uri: String): Boolean =
        entries[uri]?.stream != null || entries.values.any { it.stream?.url == uri }

    @Synchronized fun fail(uri: String): Decision {
        val entry = entries[uri] ?: return Decision.Unrelated
        if (entry.plan.attempts >= LxRecoveryPlan.Limit) return Decision.Exhausted
        if (!entry.opened) return Decision.Wait
        entries[uri] = Entry(entry.plan.next(entry.stream))
        return Decision.Retry
    }

    @Synchronized fun leave(uri: String) {
        entries.remove(uri)
        resolving.remove(uri)
    }
}
