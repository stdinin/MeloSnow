package com.lladlam.melox.core.network

import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.SourceId
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.math.BigInteger
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.interfaces.RSAPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal const val LX_TIP_RESPONSE_LIMIT = 1024 * 1024

internal data class LxTipSearchTarget(
    val platform: String,
    val query: String,
    val prefix: String = "",
    val allowFallback: Boolean = true,
)

/**
 * Anonymous HTTPS adapters for LX Music's dedicated tipSearch endpoints across
 * wy, tx, kw, kg and mg. Never attaches user cookies or session credentials.
 */
internal class LxTipSearch(
    client: OkHttpClient,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    private data class CachedSuggestions(val created: Long, val items: List<String>)
    private val cache = LinkedHashMap<Pair<String, String>, CachedSuggestions>(64, 0.75f, true)
    private val coalescer = com.lladlam.melox.core.music.provider.LxInFlightCoalescer<Pair<String, String>>()
    private val ttlNanos = TimeUnit.SECONDS.toNanos(30)
    private val http = client.newBuilder()
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(6, TimeUnit.SECONDS)
        .build()

    suspend fun suggest(platform: String, query: String): List<String> {
        val term = query.trim()
        if (term.isEmpty()) return emptyList()
        val key = platform to term
        if (term.length <= 256) {
            synchronized(cache) {
                cache[key]?.let { cached ->
                    if (nanoTime() - cached.created in 0 until ttlNanos) return cached.items.toList()
                    cache.remove(key)
                }
            }
        }
        return coalescer.run(key) {
            if (term.length <= 256) {
                synchronized(cache) {
                    cache[key]?.let { cached ->
                        if (nanoTime() - cached.created in 0 until ttlNanos) return@run cached.items.toList()
                        cache.remove(key)
                    }
                }
            }
            val request = lxTipSearchRequest(platform, term)
            val raw = executeUtf8(request)
            val items = lxTipSearchItems(platform, raw)
            // Never cache errors, empty results or unexpectedly large payloads.
            if (term.length <= 256 && items.isNotEmpty() && items.all { it.length <= 256 }) {
                synchronized(cache) {
                    cache[key] = CachedSuggestions(nanoTime(), items.toList())
                    while (cache.size > 64) cache.remove(cache.entries.first().key)
                }
            }
            items
        }
    }

    private suspend fun executeUtf8(request: Request): String = suspendCancellableCoroutine { cont ->
        val call = http.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val body = response.use { res ->
                        if (!res.isSuccessful) throw IOException("LX tipSearch HTTP ${res.code}")
                        res.body.byteStream().readBoundedBytes(LX_TIP_RESPONSE_LIMIT).toString(Charsets.UTF_8)
                    }
                    if (cont.isActive) cont.resume(body)
                } catch (error: Exception) {
                    if (cont.isActive) cont.resumeWithException(error)
                }
            }
        })
    }
}

internal fun lxTipSearchTarget(
    source: MusicSource,
    selectedPlugin: String?,
    kind: MeloXSearchKind,
    query: String,
    unifiedEnabled: Boolean,
    unifiedSources: Set<SourceId>,
): LxTipSearchTarget? {
    if (selectedPlugin != null) return null
    val trimmed = lxSearchQuery(query, kind, customPlugin = false)
    if (trimmed.isEmpty()) return null
    if (kind == MeloXSearchKind.Songs) {
        val miguQuery = LxMiguCatalog.keyword(trimmed)
        if (miguQuery != null) {
            return miguQuery.takeIf(String::isNotBlank)?.let {
                LxTipSearchTarget(platform = "mg", query = it, prefix = "咪咕：", allowFallback = false)
            }
        }
    }
    val platform = if (unifiedEnabled && kind == MeloXSearchKind.Songs) {
        val codes = unifiedSources.mapNotNull { if (it == SourceId.MiguPublicSearch) "mg" else it.builtIn?.lxTipCode() }.toSet()
        when {
            unifiedSources.size == 1 -> codes.firstOrNull()
            "kw" in codes -> "kw"
            source.lxTipCode() in codes -> source.lxTipCode()
            else -> listOf("kw", "wy", "tx", "kg", "mg").firstOrNull { it in codes }
        }
    } else {
        source.lxTipCode()
    } ?: return null
    return LxTipSearchTarget(platform = platform, query = trimmed, allowFallback = true)
}

private fun MusicSource.lxTipCode(): String? = when (this) {
    MusicSource.Netease -> "wy"
    MusicSource.QQMusic -> "tx"
    MusicSource.Kuwo -> "kw"
    MusicSource.Kugou, MusicSource.KugouLite -> "kg"
    else -> null
}

internal fun lxTipSearchRequest(platform: String, query: String): Request {
    val term = query.trim()
    require(term.isNotEmpty()) { "tipSearch query must not be blank" }
    val builder = Request.Builder()
    when (platform) {
        "kw" -> builder
            .url(
                "https://tips.kuwo.cn/t.s?corp=kuwo&newver=3&p2p=1&notrace=0&c=mbox&encoding=utf8&rformat=json"
                    .toHttpUrl().newBuilder().addQueryParameter("w", term).build(),
            )
            .header("Referer", "https://www.kuwo.cn/")
        "kg" -> builder
            .url(
                "https://searchtip.kugou.com/getSearchTip?MusicTipCount=10"
                    .toHttpUrl().newBuilder().addQueryParameter("keyword", term).build(),
            )
            .header("Referer", "https://www.kugou.com/")
        "tx" -> builder
            .url(
                "https://c.y.qq.com/splcloud/fcgi-bin/smartbox_new.fcg?is_xml=0&format=json&loginUin=0&hostUin=0&inCharset=utf8&outCharset=utf-8&notice=0&platform=yqq&needNewCode=0"
                    .toHttpUrl().newBuilder().addQueryParameter("key", term).build(),
            )
            .header("Referer", "https://y.qq.com/portal/player.html")
        "wy" -> {
            val (params, encSecKey) = lxAnonymousWeapi(JSONObject().put("s", term))
            builder
                .url("https://music.163.com/weapi/search/suggest/web")
                .header("Referer", "https://music.163.com/")
                .header("Origin", "https://music.163.com/")
                .header("User-Agent", NeteaseDeviceIdentity.WEB_USER_AGENT)
                .post(FormBody.Builder().add("params", params).add("encSecKey", encSecKey).build())
        }
        "mg" -> builder
            .url(
                "https://music.migu.cn/v3/api/search/suggest"
                    .toHttpUrl().newBuilder().addQueryParameter("keyword", term).build(),
            )
            .header("Referer", "https://music.migu.cn/v3")
        else -> throw IllegalArgumentException("Unsupported LX tipSearch platform: $platform")
    }
    return builder.build()
}

internal fun lxTipSearchItems(platform: String, rawBody: String): List<String> {
    val body = rawBody.trim()
    if (body.isEmpty()) return emptyList()
    val normalized = if (platform == "kw" && looksSingleQuotedJson(body)) {
        normalizeSingleQuotedTipJson(body)
    } else {
        body
    }
    val root = JSONObject(normalized)
    val items: List<String> = when (platform) {
        "kw" -> {
            val rows = root.optJSONArray("WORDITEMS") ?: throw IOException("LX kw tipSearch 缺少 WORDITEMS")
            buildList {
                for (i in 0 until rows.length()) {
                    val row = rows.optJSONObject(i) ?: continue
                    add(optDecodedText(row, "RELWORD"))
                }
            }
        }
        "kg" -> {
            val code = listOf("error_code", "errcode", "err_code")
                .firstOrNull { root.has(it) && !root.isNull(it) }
                ?.let { root.optInt(it, -1) } ?: 0
            if (code != 0) throw IOException("LX kg tipSearch 失败 $code")
            val records = root.optJSONArray("data")?.optJSONObject(0)?.optJSONArray("RecordDatas") ?: JSONArray()
            buildList {
                for (i in 0 until records.length()) {
                    val row = records.optJSONObject(i) ?: continue
                    add(optDecodedText(row, "HintInfo"))
                }
            }
        }
        "tx" -> {
            if (root.optInt("code", -1) != 0) throw IOException("LX tx tipSearch 失败")
            val list = root.optJSONObject("data")?.optJSONObject("song")?.optJSONArray("itemlist") ?: JSONArray()
            buildList {
                for (i in 0 until list.length()) {
                    val row = list.optJSONObject(i) ?: continue
                    val name = optDecodedText(row, "name")
                    if (name.isEmpty()) continue
                    val singer = optDecodedText(row, "singer")
                    add(if (singer.isEmpty()) name else "$name - $singer")
                }
            }
        }
        "wy" -> {
            if (root.optInt("code", -1) != 200) throw IOException("LX wy tipSearch 失败")
            val songs = root.optJSONObject("result")?.optJSONArray("songs") ?: JSONArray()
            buildList {
                for (i in 0 until songs.length()) {
                    val row = songs.optJSONObject(i) ?: continue
                    val name = optDecodedText(row, "name")
                    if (name.isEmpty()) continue
                    val artists = row.optJSONArray("artists") ?: JSONArray()
                    val singer = (0 until artists.length())
                        .mapNotNull { idx -> artists.optJSONObject(idx)?.let { optDecodedText(it, "name") }?.takeIf(String::isNotEmpty) }
                        .joinToString("、")
                    add(if (singer.isEmpty()) name else "$name - $singer")
                }
            }
        }
        "mg" -> {
            val code = listOf("code", "returnCode")
                .firstOrNull { root.has(it) && !root.isNull(it) }
                ?.let { root.optString(it) }
            if (code != "000000") throw IOException("LX mg tipSearch 失败")
            val holder = root.optJSONObject("data") ?: root
            val songs = holder.optJSONArray("songs") ?: JSONArray()
            buildList {
                for (i in 0 until songs.length()) {
                    val row = songs.optJSONObject(i) ?: continue
                    val name = optDecodedText(row, "name")
                    if (name.isEmpty()) continue
                    val singer = optDecodedText(row, "singerName")
                    add(if (singer.isEmpty()) name else "$name - $singer")
                }
            }
        }
        else -> throw IllegalArgumentException("Unsupported LX tipSearch platform: $platform")
    }
    return items.map(String::trim).filter(String::isNotEmpty).distinct().take(10)
}

private fun looksSingleQuotedJson(text: String): Boolean {
    if (!text.startsWith("{")) return false
    val firstKeyChar = text.drop(1).trimStart().firstOrNull()
    return firstKeyChar == '\''
}

private fun normalizeSingleQuotedTipJson(input: String): String = buildString(input.length + 16) {
    var inString = false
    var escape = false
    for (ch in input) {
        when {
            escape -> {
                append(ch)
                escape = false
            }
            ch == '\\' -> {
                append(ch)
                escape = true
            }
            ch == '\'' -> {
                append('"')
                inString = !inString
            }
            ch == '"' && inString -> append("\\\"")
            else -> append(ch)
        }
    }
}

private val tipHtmlEntityRegex = Regex("&(?:#x([0-9a-fA-F]{1,6})|#([0-9]{1,7})|(nbsp|apos|quot|lt|gt|amp));", RegexOption.IGNORE_CASE)

private fun optDecodedText(obj: JSONObject, key: String): String {
    if (!obj.has(key) || obj.isNull(key)) return ""
    val raw = obj.optString(key)
    if (raw.isEmpty()) return ""
    val decoded = tipHtmlEntityRegex.replace(raw) { m ->
        val hex = m.groupValues[1]
        val dec = m.groupValues[2]
        val named = m.groupValues[3]
        when {
            hex.isNotEmpty() -> hex.toIntOrNull(16)?.takeIf { it in 1..0x10FFFF }?.let { String(Character.toChars(it)) } ?: m.value
            dec.isNotEmpty() -> dec.toIntOrNull()?.takeIf { it in 1..0x10FFFF }?.let { String(Character.toChars(it)) } ?: m.value
            else -> when (named.lowercase()) {
                "nbsp" -> " "
                "apos" -> "'"
                "quot" -> "\""
                "lt" -> "<"
                "gt" -> ">"
                "amp" -> "&"
                else -> m.value
            }
        }
    }
    return decoded.trim()
}

private const val LX_WEAPI_PRESET_KEY = "0CoJUm6Qyw8W8jud"
private const val LX_WEAPI_IV = "0102030405060708"
private const val LX_WEAPI_BASE62 = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
private const val LX_WEAPI_PUBLIC_KEY_BASE64 =
    "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDgtQn2JZ34ZC28NWYpAUd98iZ37BUrX/aKzmFbt7clFSs6sXqHauqKWqdtLkF2KexO40H1YTX8z2lSgBBOAxLsvaklV8k4cBFK9snQXE9/DDaFt6Rr7iVZMldczhC0JNgTz+SHXT6CBHuX3e9SdB1Ua44oncaTWz7OBGLbCiK45wIDAQAB"

private val lxWeapiRandom = SecureRandom()
private val lxWeapiPublicKey: RSAPublicKey by lazy {
    val spec = X509EncodedKeySpec(Base64.getDecoder().decode(LX_WEAPI_PUBLIC_KEY_BASE64))
    KeyFactory.getInstance("RSA").generatePublic(spec) as RSAPublicKey
}

internal fun lxAnonymousWeapi(payload: JSONObject): Pair<String, String> {
    val secret = buildString(16) {
        repeat(16) { append(LX_WEAPI_BASE62[lxWeapiRandom.nextInt(LX_WEAPI_BASE62.length)]) }
    }
    val firstPass = Base64.getEncoder().encodeToString(
        lxAesCbc(payload.toString().toByteArray(Charsets.UTF_8), LX_WEAPI_PRESET_KEY.toByteArray(Charsets.UTF_8)),
    )
    val params = Base64.getEncoder().encodeToString(
        lxAesCbc(firstPass.toByteArray(Charsets.UTF_8), secret.toByteArray(Charsets.UTF_8)),
    )
    val message = BigInteger(1, secret.reversed().toByteArray(Charsets.UTF_8))
    val encrypted = message.modPow(lxWeapiPublicKey.publicExponent, lxWeapiPublicKey.modulus)
    val hexLength = (lxWeapiPublicKey.modulus.bitLength() + 3) / 4
    val encSecKey = encrypted.toString(16).padStart(hexLength, '0')
    return params to encSecKey
}

private fun lxAesCbc(data: ByteArray, key: ByteArray): ByteArray =
    Cipher.getInstance("AES/CBC/PKCS5Padding").run {
        init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(LX_WEAPI_IV.toByteArray(Charsets.UTF_8)))
        doFinal(data)
    }
