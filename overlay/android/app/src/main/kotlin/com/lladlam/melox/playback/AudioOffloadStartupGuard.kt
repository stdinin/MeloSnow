package com.lladlam.melox.playback

/** Limits the time we wait for an already buffered offload track to start or resume. */
internal class AudioOffloadStartupGuard {
    private var waitingSinceMs: Long? = null

    fun shouldBypass(nowMs: Long, waitingForOffload: Boolean): Boolean {
        if (!waitingForOffload) {
            reset()
            return false
        }
        val since = waitingSinceMs ?: nowMs.also { waitingSinceMs = it }
        return nowMs - since >= 2_000L
    }

    fun reset() {
        waitingSinceMs = null
    }
}
