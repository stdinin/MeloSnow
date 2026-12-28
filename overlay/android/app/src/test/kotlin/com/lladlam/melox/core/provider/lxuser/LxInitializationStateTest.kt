package com.lladlam.melox.core.provider.lxuser

import org.junit.Assert.assertEquals
import org.junit.Test

class LxInitializationStateTest {
    @Test fun registeredHandlerAloneCannotMakePendingHandshakeReady() {
        assertEquals(LxInitializationState.Waiting, lxInitializationState(false, true, true, false))
        assertEquals(LxInitializationState.TimedOut, lxInitializationState(false, true, true, true))
    }

    @Test fun handshakeAndLegacyExportCanBothBecomeReady() {
        assertEquals(LxInitializationState.Ready, lxInitializationState(true, true, true, false))
        assertEquals(LxInitializationState.Ready, lxInitializationState(false, true, false, false))
    }

    @Test fun idleScriptWithoutHandlerDoesNotBecomeReady() {
        assertEquals(LxInitializationState.MissingHandler, lxInitializationState(true, false, false, false))
    }
}
