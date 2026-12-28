package com.lladlam.melox.playback

import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.ProviderTrackMetadata
import com.lladlam.melox.core.music.provider.lxPlatformCodeOf
import com.lladlam.melox.core.network.LxMiguCatalog
import com.lladlam.melox.core.provider.lxuser.LxUserScriptMetadata
import com.lladlam.melox.core.provider.lxuser.LxUserSourceRecord
import java.util.Locale

/**
 * Decoupled 4-tier playback priority order:
 * 1. Jiexiang JS music source (when enabled)
 * 2. Other enabled LX JS music sources (in user order)
 * 3. LX-compatible native music platform
 * 4. Legacy fallback mechanism (third-party arbiter / cross-provider / CHKSZ)
 */
enum class LxPlaybackTier {
    JiexiangJsSource,
    OtherJsSources,
    LxCompatibleNative,
    LegacyFallback,
}

data class LxPlaybackAttempt(
    val tier: LxPlaybackTier,
    val succeeded: Boolean,
    val detail: String,
)

data class LxPlaybackChainResolution<T>(
    val tier: LxPlaybackTier,
    val value: T,
    val attempts: List<LxPlaybackAttempt>,
)

sealed interface LxTrackIdValidation {
    data class Valid(
        val platformCode: String,
        val normalizedId: String,
    ) : LxTrackIdValidation

    data class Invalid(
        val reason: String,
    ) : LxTrackIdValidation
}

/**
 * Recognizes Jiexiang LX JS music source scripts (e.g. `杰翔聚合音源 v2.4.9`, `杰翔音乐源`).
 * Recognition uses script metadata only and never binds public search to the script.
 */
internal fun isJiexiangSource(record: LxUserSourceRecord): Boolean = isJiexiangMetadata(record.metadata)

internal fun isJiexiangMetadata(metadata: LxUserScriptMetadata): Boolean {
    val fields = listOfNotNull(
        metadata.name,
        metadata.description,
        metadata.author,
        metadata.homepage,
    ).joinToString(" ").lowercase(Locale.ROOT)
    if (fields.isBlank()) return false
    return fields.contains("杰翔") ||
        fields.contains("jiexiang") ||
        fields.contains("baiji6/molanyinyueyuan")
}

/**
 * Orders enabled LX JS sources so Jiexiang (Tier 1) is always attempted before
 * other enabled JS sources (Tier 2), preserving relative order within each tier.
 */
internal fun orderLxScriptsForPlayback(records: List<LxUserSourceRecord>): List<LxUserSourceRecord> {
    val enabled = records.filter { it.enabled }
    val (jiexiang, others) = enabled.partition(::isJiexiangSource)
    return jiexiang + others
}

/**
 * Strict song ID mapping validation prior to calling any LX JS script or platform API.
 *
 * Prevents cross-platform ID reuse (such as sending a NetEase numeric ID to QQ Music,
 * or a QQ songmid to NetEase) and catches corrupted or mismatched metadata before a
 * bad request is issued.
 */
internal fun validateLxTrackIdMapping(
    track: MusicTrack,
    targetLxSource: String,
): LxTrackIdValidation {
    val normalizedTarget = targetLxSource.trim().lowercase(Locale.ROOT)
    val expectedCode = lxPlatformCodeOf(track.id.sourceId)
        ?: return LxTrackIdValidation.Invalid("音源 ${track.id.sourceId.value} 不支持洛雪平台映射")
    if (expectedCode != normalizedTarget) {
        return LxTrackIdValidation.Invalid(
            "禁止跨平台复用歌曲 ID：曲目属于 $expectedCode (${track.id.sourceId.value})，不能直接映射为 $normalizedTarget",
        )
    }

    val rawId = track.id.value.trim()
    if (rawId.isEmpty()) {
        return LxTrackIdValidation.Invalid("歌曲原始 ID 为空 ($normalizedTarget)")
    }

    return when (normalizedTarget) {
        "wy" -> {
            val numericId = rawId.toLongOrNull()?.takeIf { it > 0L }
                ?: return LxTrackIdValidation.Invalid("网易云歌曲 ID 非有效正整数：$rawId")
            when (val meta = track.providerMetadata) {
                is ProviderTrackMetadata.Empty -> LxTrackIdValidation.Valid("wy", numericId.toString())
                is ProviderTrackMetadata.Netease -> {
                    if (meta.numericId != numericId) {
                        LxTrackIdValidation.Invalid("网易云歌曲 ID ($numericId) 与元数据 numericId (${meta.numericId}) 不一致")
                    } else {
                        LxTrackIdValidation.Valid("wy", numericId.toString())
                    }
                }
                else -> LxTrackIdValidation.Invalid("网易云曲目携带了其他平台元数据：${meta.javaClass.simpleName}")
            }
        }

        "tx" -> {
            when (val meta = track.providerMetadata) {
                is ProviderTrackMetadata.Empty -> {
                    if (rawId.length > 128) LxTrackIdValidation.Invalid("QQ 音乐歌曲 ID 过长")
                    else LxTrackIdValidation.Valid("tx", rawId)
                }
                is ProviderTrackMetadata.QQMusic -> {
                    val mid = meta.songMid.trim()
                    if (mid.isEmpty()) LxTrackIdValidation.Invalid("QQ 音乐元数据缺少 songMid")
                    else LxTrackIdValidation.Valid("tx", mid)
                }
                else -> LxTrackIdValidation.Invalid("QQ 音乐曲目携带了其他平台元数据：${meta.javaClass.simpleName}")
            }
        }

        "kg" -> {
            when (val meta = track.providerMetadata) {
                is ProviderTrackMetadata.Empty -> LxTrackIdValidation.Valid("kg", rawId)
                is ProviderTrackMetadata.Kugou -> {
                    val hash = meta.hash.trim()
                    if (hash.isEmpty()) LxTrackIdValidation.Invalid("酷狗元数据缺少音频 hash")
                    else LxTrackIdValidation.Valid("kg", hash)
                }
                else -> LxTrackIdValidation.Invalid("酷狗曲目携带了其他平台元数据：${meta.javaClass.simpleName}")
            }
        }

        "kw" -> {
            val stripped = rawId.removePrefix("MUSIC_").trim()
            val rid = stripped.toLongOrNull()?.takeIf { it > 0L }
                ?: return LxTrackIdValidation.Invalid("酷我歌曲 ID 非有效正整数：$rawId")
            when (val meta = track.providerMetadata) {
                is ProviderTrackMetadata.Empty -> LxTrackIdValidation.Valid("kw", rid.toString())
                is ProviderTrackMetadata.Kuwo -> {
                    if (meta.mid != rid) {
                        LxTrackIdValidation.Invalid("酷我歌曲 ID ($rid) 与元数据 mid (${meta.mid}) 不一致")
                    } else {
                        LxTrackIdValidation.Valid("kw", rid.toString())
                    }
                }
                else -> LxTrackIdValidation.Invalid("酷我曲目携带了其他平台元数据：${meta.javaClass.simpleName}")
            }
        }

        "mg" -> {
            val ids = LxMiguCatalog.ids(track.id)
                ?: return LxTrackIdValidation.Invalid("咪咕歌曲 ID 格式无效：$rawId")
            when (val meta = track.providerMetadata) {
                is ProviderTrackMetadata.Empty, is ProviderTrackMetadata.Migu -> LxTrackIdValidation.Valid("mg", ids.first)
                else -> LxTrackIdValidation.Invalid("咪咕曲目携带了其他平台元数据：${meta.javaClass.simpleName}")
            }
        }

        else -> LxTrackIdValidation.Invalid("未知的洛雪平台标识：$normalizedTarget")
    }
}

/**
 * Deterministic 4-tier playback orchestrator:
 * Tier 1 (Jiexiang JS) -> Tier 2 (Other enabled JS) -> Tier 3 (LX-compatible native) -> Tier 4 (Legacy fallback).
 */
internal object LxPlaybackPriorityChain {
    fun <T : Any> resolve(
        resolveJiexiang: () -> T?,
        resolveOtherJs: () -> T?,
        resolveNative: () -> T?,
        resolveLegacyFallback: () -> T?,
    ): LxPlaybackChainResolution<T>? {
        val attempts = mutableListOf<LxPlaybackAttempt>()
        val stages: List<Pair<LxPlaybackTier, () -> T?>> = listOf(
            LxPlaybackTier.JiexiangJsSource to resolveJiexiang,
            LxPlaybackTier.OtherJsSources to resolveOtherJs,
            LxPlaybackTier.LxCompatibleNative to resolveNative,
            LxPlaybackTier.LegacyFallback to resolveLegacyFallback,
        )
        for ((tier, runner) in stages) {
            val result = lxAttempt(runner)
            val resolved = result.getOrNull()
            if (resolved != null) {
                attempts += LxPlaybackAttempt(tier, succeeded = true, detail = "ok")
                return LxPlaybackChainResolution(tier = tier, value = resolved, attempts = attempts.toList())
            }
            val reason = result.exceptionOrNull()?.message?.takeIf(String::isNotBlank) ?: "未返回可播放链接"
            attempts += LxPlaybackAttempt(tier, succeeded = false, detail = reason)
        }
        return null
    }
}

internal fun lxNativePlatformSupported(source: MusicSource?): Boolean = MeloSnowLxPolicy.handles(source)
