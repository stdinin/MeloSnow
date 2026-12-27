package com.lladlam.melox.core.provider.kuwo

/**
 * Kuwo's legacy catalog returns JSON-like objects with single-quoted strings.
 * Convert only delimiters, preserving escaped characters and literal double
 * quotes inside these strings. Normally quoted JSON strings are left intact.
 */
internal object KuwoJsonNormalizer {
    fun normalize(input: String): String = buildString(input.length) {
        var quote: Char? = null
        var index = 0
        while (index < input.length) {
            val char = input[index++]
            when {
                quote == null -> {
                    if (char == '\'' || char == '"') {
                        quote = char
                        append('"')
                    } else append(char)
                }
                char == '\\' && index < input.length -> {
                    val escaped = input[index++]
                    // JSON does not use a backslash for an apostrophe.
                    if (escaped != '\'') append('\\')
                    append(escaped)
                }
                char == quote -> {
                    append('"')
                    quote = null
                }
                quote == '\'' && char == '"' -> append("\\\"")
                else -> append(char)
            }
        }
    }
}
