package com.lladlam.melox.core.network

/** Migu is a song-only route. Catalog tabs and their suggestions use the plain keyword. */
internal fun lxSearchQuery(raw: String, kind: MeloXSearchKind, customPlugin: Boolean): String {
    val trimmed = raw.trim()
    return if (!customPlugin && kind != MeloXSearchKind.Songs)
        LxMiguCatalog.keyword(trimmed) ?: trimmed
    else trimmed
}
