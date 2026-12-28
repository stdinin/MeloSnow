package com.lladlam.melox.core.music.provider

import org.junit.Assert.*
import org.junit.Test

class LibrarySyncProtocolTest {
    private fun op(
        key: String = "netease:123",
        device: String = "device_A001",
        counter: Long = 1,
        deleted: Boolean = false,
        payload: String? = if (deleted) null else """{"title":"Song"}""",
    ) = LibrarySyncOperation(
        kind = LibraryEntityKind.FAVORITE,
        entityKey = key,
        deviceId = device,
        counter = counter,
        modifiedAtMillis = counter * 1_000,
        deleted = deleted,
        payload = payload,
    )

    @Test fun envelopeRoundTripsAndKeepsTombstones() {
        val envelope = LibrarySyncEnvelope("device_A001", 10_000, listOf(op(), op("netease:gone", counter = 2, deleted = true)))
        val decoded = LibrarySyncEnvelope.decode(envelope.encode())
        assertEquals(envelope, decoded)
        assertTrue(decoded.operations.last().deleted)
        assertNull(decoded.operations.last().payload)
    }

    @Test fun mergeIsIdempotentAndIndependentOfInputOrder() {
        val local = listOf(op(counter = 2), op("netease:other", counter = 1))
        val remote = listOf(op(counter = 3, device = "device_B002"), op("netease:new", counter = 4, device = "device_B002"))
        val first = LibrarySyncProtocol.merge(local, remote)
        assertEquals(first, LibrarySyncProtocol.merge(first, remote))
        assertEquals(first, LibrarySyncProtocol.merge(remote.reversed(), local.reversed()))
    }

    @Test fun concurrentEditsUseStableDeviceTieBreakAndDeletionIsNotSpecialCasedAway() {
        val a = op(counter = 7, device = "device_A001")
        val b = op(counter = 7, device = "device_B002", payload = """{"title":"Remote"}""")
        assertEquals(b, LibrarySyncProtocol.merge(listOf(a), listOf(b)).single())

        val tombstone = op(counter = 8, device = "device_A001", deleted = true)
        assertEquals(tombstone, LibrarySyncProtocol.merge(listOf(b), listOf(tombstone)).single())
        // A stale full snapshot cannot resurrect the deleted entity.
        assertEquals(tombstone, LibrarySyncProtocol.merge(listOf(tombstone), listOf(a)).single())
    }

    @Test fun sameDeviceSameCounterWithDifferentContentIsRejected() {
        assertTrue(runCatching {
            LibrarySyncProtocol.merge(listOf(op(counter = 3)), listOf(op(counter = 3, payload = """{"title":"Changed"}""")))
        }.isFailure)
    }

    @Test fun nextCounterAdvancesPastLocalAndRemoteClocks() {
        assertEquals(10L, LibrarySyncProtocol.nextCounter(listOf(op(counter = 9)), 4))
        assertEquals(5L, LibrarySyncProtocol.nextCounter(listOf(op(counter = 3)), 4))
        assertEquals(1L, LibrarySyncProtocol.nextCounter(emptyList(), 0))
    }

    @Test fun logicalClockOverflowIsRejected() {
        assertTrue(runCatching {
            LibrarySyncProtocol.nextCounter(emptyList(), Long.MAX_VALUE)
        }.isFailure)
    }

    @Test fun malformedVersionsAndUnsafeBoundsAreRejected() {
        val valid = LibrarySyncEnvelope("device_A001", 1, listOf(op())).encode().decodeToString()
        assertTrue(runCatching {
            LibrarySyncEnvelope.decode(valid.replace("\"version\":1", "\"version\":2").toByteArray())
        }.isFailure)
        assertTrue(runCatching {
            LibrarySyncEnvelope.decode(ByteArray(8 * 1024 * 1024 + 1))
        }.isFailure)
        assertTrue(runCatching {
            op(device = "short")
        }.isFailure)
        assertTrue(runCatching {
            op(counter = 0)
        }.isFailure)
    }

    @Test fun credentialAndDevicePrivateFieldsAreRejectedRecursively() {
        for (payload in listOf(
            """{"token":"do-not-sync"}""",
            """{"metadata":{"cookie":"do-not-sync"}}""",
            """{"provider":{"playlistWriteScope":"private"}}"""
        )) {
            assertTrue(runCatching { op(payload = payload) }.isFailure)
        }
    }

    @Test fun duplicateLogicalClockInOneEnvelopeIsRejected() {
        assertTrue(runCatching {
            LibrarySyncEnvelope("device_A001", 1, listOf(op(counter = 1), op("other", counter = 1)))
        }.isFailure)
    }
}
