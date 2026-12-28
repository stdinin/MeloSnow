package com.lladlam.melox.core.provider.lxuser

import org.junit.Assert.*
import org.junit.Test

class LxDiagnosticPolicyTest {
    @Test fun endpointDropsCredentialsAndSignedPathQueryAndFragment() {
        val raw = "https://user:secret@example.invalid/private-token/path?key=private#secret"
        val logged = lxDiagnosticEndpoint(raw)
        assertEquals("https://example.invalid/", logged)
        assertEquals("<invalid-url>", lxDiagnosticEndpoint("file:///local-secret"))
    }

    @Test fun responseDiagnosticsNeverPrintArbitraryKeysOrMessageValues() {
        val shape = lxDiagnosticResponseShape(mapOf("code" to 403, "msg" to "Bearer secret", "private-key" to "secret"))
        assertTrue(shape.contains("code=403"))
        assertFalse(shape.contains("secret"))
        assertFalse(shape.contains("private-key"))
        assertFalse(lxDiagnosticResponseShape(mapOf("code" to "private-code")).contains("private-code"))
    }

    @Test fun updateNoticeRequiresTextAndDropsUnsafeOrOverlongLinks() {
        assertNull(parseLxUpdateNotice(mapOf("log" to 1)))
        assertNull(parseLxUpdateNotice(mapOf("log" to " ")))
        for (url in listOf("file:///private.js", "javascript:alert(1)", "https://user:pass@example.invalid/a", "https://example.invalid/" + "a".repeat(1024))) {
            assertNull(parseLxUpdateNotice(mapOf("log" to "available", "updateUrl" to url))!!.updateUrl)
        }
        val good = "https://example.invalid/source.js"
        val notice = parseLxUpdateNotice(mapOf("log" to "a".repeat(2000), "updateUrl" to good))!!
        assertEquals(1024, notice.log.length)
        assertEquals(good, notice.updateUrl)
    }
}
