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
    private data class Resolution(val startedAt: Long, val callers: Int = 1)

    private val resolving = mutableMapOf<String, Resolution>()

    enum class Decision { Retry, Wait, Exhausted, Unrelated }
    enum class Lookup { Idle, Pending, TimedOut }

    @Synchronized fun begin(uri: String): LxRecoveryPlan {
        val current = resolving[uri]
        resolving[uri] = current?.copy(callers = current.callers + 1) ?: Resolution(elapsedMs())
        return plan(uri)
    }

    @Synchronized fun finish(uri: String) {
        val current = resolving[uri] ?: return
        if (current.callers == 1) resolving.remove(uri)
        else resolving[uri] = current.copy(callers = current.callers - 1)
    }

    @Synchronized fun lookup(uri: String): Lookup {
        val current = resolving[uri] ?: return Lookup.Idle
        return if (elapsedMs() - current.startedAt < LX_RESOLUTION_GRACE_MS) Lookup.Pending else Lookup.TimedOut
    }

    @Synchronized fun plan(uri: String): LxRecoveryPlan = entries[uri]?.plan ?: LxRecoveryPlan.Initial

    /** Old loaders cannot publish the URL or provenance of a superseded recovery. */
    @Synchronized fun opened(uri: String, plan: LxRecoveryPlan, stream: LxOpenedStream?): Boolean {
        if (plan != this.plan(uri)) return false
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
    }
}
