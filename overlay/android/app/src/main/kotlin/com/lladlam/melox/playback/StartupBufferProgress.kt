package com.lladlam.melox.playback

/** Treat growth of Media3's buffered duration as progress, including on a slow connection. */
internal class StartupBufferProgress {
    private var stream: LxStreamRecovery.Backup? = null
    private var bufferedMs = 0L
    private var advancedAtMs = 0L

    fun observe(backup: LxStreamRecovery.Backup, now: Long, durationMs: Long): Long {
        if (backup !== stream || durationMs < bufferedMs || durationMs - bufferedMs >= 200L) {
            stream = backup
            bufferedMs = durationMs
            advancedAtMs = now
        }
        return now - advancedAtMs
    }

    fun reset() {
        stream = null
    }
}
