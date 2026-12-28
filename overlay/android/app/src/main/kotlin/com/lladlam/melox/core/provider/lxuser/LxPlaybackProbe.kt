package com.lladlam.melox.core.provider.lxuser

internal val LxMusicPlatforms = listOf("kw", "kg", "tx", "wy", "mg")

/** Null means the capability result is no longer authorized for publication. */
internal fun probeLxPlaybackPlatforms(isCurrent: () -> Boolean, inspect: () -> (String) -> Boolean): List<String>? {
    if (!isCurrent()) return null
    val supportsPlayback = inspect()
    val platforms = LxMusicPlatforms.filter(supportsPlayback)
    return platforms.takeIf { isCurrent() }
}
