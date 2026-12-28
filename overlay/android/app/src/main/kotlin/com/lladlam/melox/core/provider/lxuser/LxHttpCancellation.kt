package com.lladlam.melox.core.provider.lxuser

/** Remembers a script's abort even when the HTTP worker has not constructed its call yet. */
internal class LxHttpCancellation {
    @Volatile var cancelled = false
        private set
    private var cancelCall: (() -> Unit)? = null

    @Synchronized
    fun attach(cancel: () -> Unit): Boolean {
        if (cancelled) return false
        cancelCall = cancel
        return true
    }

    @Synchronized
    fun detach() { cancelCall = null }

    fun cancel() {
        val active = synchronized(this) {
            cancelled = true
            cancelCall.also { cancelCall = null }
        }
        active?.invoke()
    }
}
