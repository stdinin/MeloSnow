package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.account.InMemorySharedPreferences
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.SourceId
import org.junit.Assert.*
import org.junit.Test

class MiguSearchSelectionTest {
    private val wy = SourceId.fromBuiltIn(MusicSource.Netease)
    private val tx = SourceId.fromBuiltIn(MusicSource.QQMusic)
    private val mg = SourceId.MiguPublicSearch
    private val plugin = requireNotNull(SourceId.parse("plugin:org.example.music"))
    private fun prefs() = InMemorySharedPreferences().apply {
        edit().putString("selected_source_id", wy.value).apply()
    }
    private fun scope(p: InMemorySharedPreferences) = MusicProviderSelectionStore.unifiedPreferences(p)

    @Test fun optInPreservesOtherSourcesAndLegacyConsumers() {
        val p = prefs()
        val s = scope(p)
        assertEquals(setOf(wy), s.searchSourceIds())
        s.setEnabled(true)
        s.setNativeEnabled(MusicSource.QQMusic, true)
        s.setPluginEnabled(plugin, true)
        assertEquals(setOf(wy, tx, plugin, mg), s.setMiguSearchEnabled(true))
        assertEquals(setOf(wy, tx, plugin), s.sourceIds())
        assertEquals(setOf(wy, tx, plugin, mg), scope(p).searchSourceIds())
        assertEquals(setOf(wy, tx, plugin), s.setMiguSearchEnabled(false))
        assertEquals("咪咕音乐", mg.displayName)
        assertNull(mg.builtIn)
    }

    @Test fun miguOnlyPersistsAcrossRestartAndGlobalToggle() {
        val p = prefs()
        val s = scope(p)
        s.setEnabled(true)
        s.setMiguSearchEnabled(true)
        s.setNativeEnabled(MusicSource.Netease, false)
        assertEquals(setOf(mg), s.searchSourceIds())
        assertEquals(setOf(wy), s.sourceIds())
        assertEquals(setOf(mg), s.setMiguSearchEnabled(true))
        s.setEnabled(false)
        s.setEnabled(true)
        assertEquals(setOf(mg), scope(p).searchSourceIds())
        assertEquals(setOf(wy), s.setMiguSearchEnabled(false))
    }

    @Test fun miguDoesNotConsumePluginCapacityOrEnterPluginPreference() {
        val p = prefs()
        val s = scope(p)
        repeat(32) { s.setPluginEnabled(requireNotNull(SourceId.parse("plugin:org.example.p$it")), true) }
        s.setMiguSearchEnabled(true)
        assertEquals(32, p.getStringSet("unified_plugin_sources", null)!!.size)
        assertFalse(p.getStringSet("unified_plugin_sources", null)!!.contains(mg.value))
        assertThrows(IllegalArgumentException::class.java) { s.setPluginEnabled(mg, true) }
        assertTrue(mg in s.searchSourceIds())
        assertFalse(mg in s.sourceIds())
    }
}
