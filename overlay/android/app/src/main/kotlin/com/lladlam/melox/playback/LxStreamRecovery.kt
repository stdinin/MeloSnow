package com.lladlam.melox.playback

/** A playback-only constraint. Downloads, analysis and other queue entries have their own resolution. */
internal data class LxRecoveryPlan(
    val attempts: Int = 0,
    val failedUrls: Set<String> = emptySet(),
    val failedScripts: Set<String> = emptySet(),
    private val refreshStream: LxOpenedStream? = null,
) {
    fun allowsScript(id: String): Boolean = attempts < Limit || id !in failedScripts

    fun allowsUrl(url: String): Boolean = url !in failedUrls

    fun preferredRefreshScript(sourceCode: String): String? =
        refreshStream?.takeIf { it.sourceCode == sourceCode }?.scriptId

    fun next(stream: LxOpenedStream?): LxRecoveryPlan = copy(
        attempts = attempts + 1,
        failedUrls = stream?.let { failedUrls + it.url } ?: failedUrls,
        failedScripts = stream?.let { failedScripts + it.scriptId } ?: failedScripts,
        refreshStream = stream.takeIf { attempts == 0 },
    )

    companion object {
        const val Limit = 2
        val Initial = LxRecoveryPlan()
    }
}

internal data class LxOpenedStream(
    val scriptId: String,
    val url: String,
    val sourceCode: String? = null,
)

internal const val LX_RESOLUTION_GRACE_MS = 45_000L

internal class LxStreamRecovery(private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000L }) {
    private data class Entry(
        val plan: LxRecoveryPlan,
        val stream: LxOpenedStream? = null,
        val openedAtMs: Long? = null,
        val backup: Backup? = null,
        val resolutionRetried: Boolean = false,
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

    class Backup internal constructor(internal val plan: LxRecoveryPlan)

    /** Preparing a candidate does not spend a retry or retire the playing URL. */
    @Synchronized fun backup(uri: String): Backup? = entries[uri]?.backup

    @Synchronized fun useBackup(uri: String, backup: Backup): Decision {
        if (entries[uri]?.backup !== backup || lookup(uri) != Lookup.Idle) return Decision.Wait
        return fail(uri)
    }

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
        if (stream == null && plan == LxRecoveryPlan.Initial) {
            entries.remove(uri)
        } else {
            val previous = entries[uri]
            val openedAt = previous?.openedAtMs?.takeIf { previous.stream == stream } ?: elapsedMs()
            val backup = if (plan.attempts == 0 && stream != null) {
                previous?.backup?.takeIf { previous.stream == stream } ?: Backup(plan.next(stream))
            } else null
            entries[uri] = Entry(plan, stream, openedAt, backup, previous?.resolutionRetried == true)
        }
        return true
    }

    @Synchronized fun isLxLink(uri: String): Boolean =
        entries[uri]?.stream != null || entries.values.any { it.stream?.url == uri }

    @Synchronized fun bufferingTimedOut(uri: String, streamTimeoutMs: Long): Decision {
        when (lookup(uri)) {
            Lookup.Pending -> return Decision.Wait
            Lookup.TimedOut -> return Decision.Exhausted
            Lookup.Idle -> Unit
        }
        val entry = entries[uri] ?: return Decision.Unrelated
        val openedAt = entry.openedAtMs
        if (entry.stream != null && openedAt != null && elapsedMs() - openedAt < streamTimeoutMs) {
            return Decision.Wait
        }
        return fail(uri)
    }

    @Synchronized fun fail(uri: String): Decision {
        val entry = entries[uri] ?: return Decision.Unrelated
        if (entry.plan.attempts >= LxRecoveryPlan.Limit) return Decision.Exhausted
        if (entry.openedAtMs == null) return Decision.Wait
        entries[uri] = Entry(entry.plan.next(entry.stream), resolutionRetried = entry.resolutionRetried)
        return Decision.Retry
    }

    @Synchronized fun retryResolutionTimeout(uri: String): Decision {
        val entry = entries[uri] ?: Entry(LxRecoveryPlan.Initial)
        if (entry.resolutionRetried) return Decision.Exhausted
        // A timeout can occur before any media URL is opened. Keep the stream
        // recovery budget separate and allow one fresh resolve for this visit.
        entries[uri] = entry.copy(resolutionRetried = true)
        return Decision.Retry
    }

    @Synchronized fun leave(uri: String) {
        entries.remove(uri)
        resolving.remove(uri)
    }
}
