package com.lladlam.melox.core.provider.lxuser

internal enum class LxInitializationState { Ready, Waiting, MissingHandler, TimedOut }

internal fun lxInitializationState(
    inited: Boolean,
    hasHandler: Boolean,
    pending: Boolean,
    expired: Boolean,
): LxInitializationState = when {
    inited && hasHandler -> LxInitializationState.Ready
    !pending -> if (hasHandler) LxInitializationState.Ready else LxInitializationState.MissingHandler
    expired -> LxInitializationState.TimedOut
    else -> LxInitializationState.Waiting
}
