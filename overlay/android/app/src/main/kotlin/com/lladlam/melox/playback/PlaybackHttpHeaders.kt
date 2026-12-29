package com.lladlam.melox.playback

import java.util.Locale

internal fun playbackHttpHeaders(requestHeaders: Map<String, String>): Map<String, String> = buildMap {
    put("user-agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36")
    put("referer", "https://music.163.com/")
    // Media3 merges its default and DataSpec headers using case-sensitive keys.
    // Merge here first so a source's header consistently overrides the default.
    requestHeaders.forEach { (name, value) -> put(name.lowercase(Locale.ROOT), value) }
}
