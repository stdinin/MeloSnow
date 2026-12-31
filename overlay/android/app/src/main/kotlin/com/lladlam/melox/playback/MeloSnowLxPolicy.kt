package com.lladlam.melox.playback

import com.lladlam.melox.core.audio.MeloXPlaybackUnavailableException
import com.lladlam.melox.core.music.model.MusicSource
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale
import com.lladlam.melox.core.music.model.*

internal object MeloSnowLxPolicy {
    const val ttlMs = 120_000L

    fun handles(source: MusicSource?) = when (source) {
        MusicSource.Netease, MusicSource.QQMusic, MusicSource.Kuwo,
        MusicSource.Kugou, MusicSource.KugouLite -> true
        else -> false
    }

    fun requireConsent(enabled: Boolean, membershipOnly: Boolean) {
        if (!enabled) throw MeloXPlaybackUnavailableException("请先在设置中授权并导入洛雪音源")
        if (membershipOnly) throw MeloXPlaybackUnavailableException("仅限会员补源与当前仅用洛雪的策略冲突，未调用音源")
    }

    // Never forward account cookies, authorization, hop-by-hop or byte-range headers.
    private val allowed = setOf("user-agent", "referer", "origin", "accept", "accept-language")
    fun headers(raw: Any?): Map<String, String> {
        val result = linkedMapOf<String, String>()
        for ((key, value) in raw as? Map<*, *> ?: return emptyMap()) {
            val name = (key as? String)?.lowercase(Locale.ROOT) ?: continue
            if (name !in allowed || value !is String || value.length !in 1..2048) continue
            if (value.all { it.code in 32..126 }) result[name] = value
        }
        return result
    }

    // An LX URL can point to a different origin. Media3 constructs byte ranges from DataSpec.
    fun mediaHeaders(lx: Boolean, original: Map<String, String>, resolved: Map<String, String>) =
        if (lx) headers(resolved) else original + resolved

    fun url(raw: Any?): String? {
        val value = (raw as? String)?.trim() ?: return null
        if (value.any { it.code < 32 } || !value.startsWith("http://") && !value.startsWith("https://")) return null
        val url = value.toHttpUrlOrNull() ?: return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        return url.toString()
    }

    fun cacheScope(enabled: Boolean, membershipOnly: Boolean, scripts: String) =
        "lx-v1:$enabled:$membershipOnly:$scripts"

    fun mediaKey(input: String, result: LxUserPlaybackResult): String {
        val value = listOf(input, result.sourceId, result.sourceQuality, result.url,
            result.requestHeaders.toSortedMap().toString()).joinToString("\u0000")
        return "lx:" + java.security.MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

/** Only ordinary source failures may advance to another quality, script or provider. */
internal inline fun <T> lxAttempt(block: () -> T): Result<T> {
    if (Thread.currentThread().isInterrupted) throw InterruptedException("LX request interrupted")
    return try {
        Result.success(block())
    } catch (e: Exception) {
        val cause = if (e is java.util.concurrent.ExecutionException) e.cause ?: e else e
        when (cause) {
            is java.util.concurrent.CancellationException -> throw cause
            is InterruptedException -> {
                Thread.currentThread().interrupt()
                throw cause
            }
            is Error -> throw cause
        }
        Result.failure(e)
    }
}

/** Older runtimes can return the first declared quality even if it exceeds the request. */
internal fun lxNegotiatedQualities(requested: String, negotiate: (String) -> String): Sequence<String> {
    val allowed = lxQualityFallbacks(requested)
    return allowed.asSequence().map(negotiate).filter { it in allowed }.distinct()
}

/** Coalesce only identical musicInfo inputs. A pending ID-only lookup must not suppress a richer match. */
internal data class LxRequestKey(
    val track: MusicTrack,
    val quality: AudioQualityTier,
    val scripts: String,
    val recovery: LxRecoveryPlan = LxRecoveryPlan.Initial,
    val allowCrossPlatform: Boolean = true,
)

/** Small bounded negative cache. Never persist signed URLs or wall-clock timestamps. */
internal class LxFailedLinks(private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L }) {
    private val failed = linkedMapOf<String, Long>()

    @Synchronized fun reject(url: String) {
        failed.remove(url)
        failed[url] = nowMs()
        if (failed.size > 64) failed.remove(failed.keys.first())
    }

    @Synchronized fun accepts(url: String): Boolean {
        val time = failed[url] ?: return true
        if (nowMs() - time < 15_000L) return false
        failed.remove(url)
        return true
    }
}

internal fun lxLocatorMetadata(track: MusicTrack): Map<String, String> = buildMap {
    if (!MeloSnowLxPolicy.handles(track.id.sourceId.builtIn)) return@buildMap
    lxRecordingCode(track.isrc)?.let { put("lxIsrc", it) }
    track.album?.let { album ->
        if (album.name.isNotBlank()) put("lxAlbum", album.name.take(512))
        album.id?.takeIf { it.sourceId == track.id.sourceId && it.value.length <= 256 }
            ?.let { put("lxAlbumId", it.value) }
    }
}

internal fun lxLocatorAlbum(source: SourceId, read: (String) -> String?): MusicAlbumRef? {
    if (!MeloSnowLxPolicy.handles(source.builtIn)) return null
    val name = read("lxAlbum")?.take(512).orEmpty()
    val id = read("lxAlbumId")?.takeIf { it.isNotBlank() && it.length <= 256 }
    if (id == null && name.isBlank()) return null
    return MusicAlbumRef(id?.let { MusicResourceId(source, it) }, name)
}
