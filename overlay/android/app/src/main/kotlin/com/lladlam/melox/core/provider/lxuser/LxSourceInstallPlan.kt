package com.lladlam.melox.core.provider.lxuser

internal data class LxSourceInstallPlan(
    val record: LxUserSourceRecord,
    val retained: List<LxUserSourceRecord>,
)

/** A replacement gets a new immutable identity so stale sessions and media caches cannot be reused. */
internal fun planLxSourceInstall(
    previous: List<LxUserSourceRecord>,
    candidate: LxUserSourceRecord,
    replaceId: String?,
    maxSources: Int,
): LxSourceInstallPlan {
    require(maxSources > 0)
    require(previous.none { it.id == candidate.id }) { "Duplicate LX source ID" }
    if (replaceId == null) return LxSourceInstallPlan(candidate, (previous + candidate).takeLast(maxSources))
    val index = previous.indexOfFirst { it.id == replaceId }
    require(index >= 0) { "要更新的音乐源已被删除或替换，请重新选择" }
    val replacement = candidate.copy(enabled = previous[index].enabled)
    return LxSourceInstallPlan(replacement, previous.toMutableList().also { it[index] = replacement })
}
