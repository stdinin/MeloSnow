package com.lladlam.melox.core.provider.lxuser

import org.junit.Assert.*
import org.junit.Test

class LxConfigurationRevisionTest {
    @Test fun restoredSourceListCannotReusePreRevocationScope() {
        val revisions = LxConfigurationRevision()
        val initial = revisions.cacheIdentity(listOf("first", "second"))
        assertEquals(initial, revisions.cacheIdentity(listOf("first", "second")))
        revisions.advance()
        val disabled = revisions.cacheIdentity(listOf("first"))
        assertNotEquals(initial, disabled)
        revisions.advance()
        val restored = revisions.cacheIdentity(listOf("first", "second"))
        assertNotEquals(initial, restored)
        assertNotEquals(disabled, restored)
    }

    @Test fun consentAndMembershipChangesInvalidateEvenUnchangedSourceIds() {
        val revisions = LxConfigurationRevision()
        val initial = revisions.cacheIdentity(listOf("fixture"))
        revisions.advance()
        assertNotEquals(initial, revisions.cacheIdentity(listOf("fixture")))
    }
}
