package com.lladlam.melox.core.provider.lxuser

/** A missing declaration is legacy. An explicit empty declaration grants no capabilities. */
internal class LxDeclaredCapabilities {
    private var declared = false
    private val sources = mutableMapOf<String, List<String>>()
    private val actions = mutableMapOf<String, Set<String>>()

    fun beginDeclaration() { declared = true }

    fun addMusicSource(source: String, qualities: List<String>, supportedActions: List<String>) {
        sources[source] = qualities
        actions[source] = supportedActions.toSet()
    }

    fun qualities(source: String): List<String> = sources[source].orEmpty()

    fun supportsSource(source: String): Boolean = !declared || source in sources

    fun supportsAction(source: String, action: String): Boolean =
        !declared || action in actions[source].orEmpty()

    override fun toString(): String = sources.toString()
}
