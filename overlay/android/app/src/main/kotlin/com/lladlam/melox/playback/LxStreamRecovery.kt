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

internal class LxStreamRecovery {
    private data class Entry(
        val plan: LxRecoveryPlan,
        val stream: LxOpenedStream? = null,
        val opened: Boolean = false,
    )

    private val entries = object : LinkedHashMap<String, Entry>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean = size > 64
    }
    private val resolving = mutableMapOf<String, Int>()

    enum class Decision { Retry, Wait, Exhausted, Unrelated }

    @Synchronized fun begin(uri: String): LxRecoveryPlan {
        resolving[uri] = (resolving[uri] ?: 0) + 1
        return plan(uri)
    }

    @Synchronized fun finish(uri: String) {
        val count = resolving[uri] ?: return
        if (count == 1) resolving.remove(uri) else resolving[uri] = count - 1
    }

    @Synchronized fun isResolving(uri: String): Boolean = uri in resolving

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
