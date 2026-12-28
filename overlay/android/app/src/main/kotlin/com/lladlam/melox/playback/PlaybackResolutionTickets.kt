package com.lladlam.melox.playback

import java.io.IOException
import java.util.concurrent.CompletableFuture

/** Called under the same lock that protects the cached playback URLs. */
internal fun <K, V> MutableMap<K, CompletableFuture<V>>.retirePlaybackTickets(matches: (K) -> Boolean) {
    val tickets = entries.iterator()
    while (tickets.hasNext()) {
        val entry = tickets.next()
        if (!matches(entry.key)) continue
        val ticket = entry.value
        tickets.remove()
        ticket.completeExceptionally(invalidatedPlaybackResolution())
    }
}

/** An obsolete owner can neither publish its result nor overwrite a newer owner's cache entry. */
internal fun <K, V> MutableMap<K, CompletableFuture<V>>.publishPlaybackTicket(
    key: K,
    ticket: CompletableFuture<V>,
    result: V,
    store: () -> Unit,
) {
    if (this[key] !== ticket) throw invalidatedPlaybackResolution()
    store()
    ticket.complete(result)
}

private fun invalidatedPlaybackResolution() = IOException("Playback resolution was invalidated")
