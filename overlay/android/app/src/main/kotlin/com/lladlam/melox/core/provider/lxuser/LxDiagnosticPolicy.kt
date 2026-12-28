package com.lladlam.melox.core.provider.lxuser

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Keep the origin for connectivity diagnosis, but never include a tokenized path, query or userinfo. */
internal fun lxDiagnosticEndpoint(raw: String): String =
    raw.toHttpUrlOrNull()?.newBuilder()?.username("")?.password("")?.encodedPath("/")
        ?.query(null)?.fragment(null)?.build()?.toString() ?: "<invalid-url>"

/** Only known field names and bounded numeric business codes are useful diagnostics. */
internal fun lxDiagnosticResponseShape(value: Any?): String = when (value) {
    is Map<*, *> -> {
        val known = listOf("code", "status", "data", "url", "msg", "message", "headers", "body")
            .filter { value.containsKey(it) }
        val code = value["code"]?.let { if (it is Number || it is String) it.toString() else null }
            ?.takeIf { it.matches(Regex("-?[0-9]{1,12}")) }
        "object:${value.size} fields=${known.joinToString(",")}" + if (code == null) "" else " code=$code"
    }
    is List<*> -> "array:${value.size}"
    is ByteArray -> "bytes:${value.size}"
    is String -> "text:${value.length}"
    null -> "null"
    else -> value.javaClass.simpleName
}

internal data class LxUpdateNotice(val log: String, val updateUrl: String?)

/** Accept only a bounded HTTP(S) update link; never download or execute it automatically. */
internal fun parseLxUpdateNotice(payload: Map<*, *>): LxUpdateNotice? {
    val log = (payload["log"] as? String)?.takeIf { it.isNotBlank() } ?: return null
    val updateUrl = (payload["updateUrl"] as? String)?.takeIf { raw ->
        raw.length <= 1024 && raw.none(Char::isWhitespace) &&
            raw.toHttpUrlOrNull()?.let { it.username.isEmpty() && it.password.isEmpty() } == true
    }
    return LxUpdateNotice(log.take(1024), updateUrl)
}
