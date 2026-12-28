package com.lladlam.melox.playback

import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import org.junit.Assert.*
import org.junit.Test

class PlaybackResolutionTicketsTest {
    @Test fun retiringASongNotifiesItsWaitersAndLeavesOtherSongsAlone() {
        val old = CompletableFuture<String>()
        val other = CompletableFuture<String>()
        val tickets = mutableMapOf("song" to old, "other" to other)
        tickets.retirePlaybackTickets { it == "song" }
        val error = assertThrows(ExecutionException::class.java) { old.get() }
        assertTrue(error.cause is IOException)
        assertFalse(other.isDone)
        assertEquals(mapOf("other" to other), tickets)
    }

    @Test fun obsoleteOwnerCannotReplaceFreshCache() {
        val old = CompletableFuture<String>()
        val fresh = CompletableFuture<String>()
        val tickets = mutableMapOf("song" to old)
        var cached: String? = null
        tickets.retirePlaybackTickets { it == "song" }
        tickets["song"] = fresh
        tickets.publishPlaybackTicket("song", fresh, "fresh") { cached = "fresh" }
        assertThrows(IOException::class.java) {
            tickets.publishPlaybackTicket("song", old, "stale") { cached = "stale" }
        }
        assertEquals("fresh", cached)
        assertEquals("fresh", fresh.get())
    }
}
