package com.lladlam.melox.playback

import androidx.media3.common.Player

/** Keep the queue intact while forcing Media3 to discard the old media period and reopen its data source. */
internal fun reopenPlaybackStream(player: Player, index: Int, positionMs: Long) {
    player.stop()
    player.seekTo(index, positionMs.coerceAtLeast(0L))
    player.prepare()
}
