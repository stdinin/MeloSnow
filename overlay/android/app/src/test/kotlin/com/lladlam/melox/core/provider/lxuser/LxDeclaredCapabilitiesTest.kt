package com.lladlam.melox.core.provider.lxuser

import org.junit.Assert.*
import org.junit.Test

class LxDeclaredCapabilitiesTest {
    @Test fun legacyMissingDeclarationRetainsProbing() {
        val capabilities = LxDeclaredCapabilities()
        assertTrue(capabilities.supportsSource("kw"))
        assertTrue(capabilities.supportsAction("kw", "musicUrl"))
    }

    @Test fun explicitEmptyOrUnsupportedDeclarationsDoNotTriggerPlayback() {
        val capabilities = LxDeclaredCapabilities()
        capabilities.beginDeclaration()
        assertFalse(capabilities.supportsSource("kw"))
        assertFalse(capabilities.supportsAction("kw", "musicUrl"))
        capabilities.addMusicSource("kw", emptyList(), emptyList())
        assertTrue(capabilities.supportsSource("kw"))
        assertFalse(capabilities.supportsSource("tx"))
        assertFalse(capabilities.supportsAction("kw", "musicUrl"))
    }

    @Test fun lyricOnlySourceCanHaveNoAudioQualities() {
        val capabilities = LxDeclaredCapabilities()
        capabilities.beginDeclaration()
        capabilities.addMusicSource("local", emptyList(), listOf("lyric"))
        assertTrue(capabilities.supportsSource("local"))
        assertTrue(capabilities.supportsAction("local", "lyric"))
        assertFalse(capabilities.supportsAction("local", "musicUrl"))
    }
}
