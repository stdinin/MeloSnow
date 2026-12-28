package com.lladlam.melox.core.provider.lxuser

import java.util.concurrent.atomic.AtomicLong

/** In-process generation prevents disable/re-enable and consent-revocation ABA cache hits. */
internal class LxConfigurationRevision {
    private val generation = AtomicLong(0)
    fun advance() { generation.incrementAndGet() }
    fun cacheIdentity(orderedIds: List<String>): String = "${generation.get()}:${orderedIds.joinToString("|")}"

    companion object {
        val process = LxConfigurationRevision()
    }
}
