package com.officecam.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreTest {
    @Test fun generatedCodesUseTheAlphabetAndParse() {
        repeat(500) {
            val code = PairingCode.generate()
            assertEquals(PairingCode.LENGTH, code.length)
            assertTrue(code.all { it in PairingCode.ALPHABET })
            assertEquals(code, PairingCode.parse(code))
        }
    }

    @Test fun parsesTypedAndScannedForms() {
        assertEquals("ABCD2345", PairingCode.parse(" abcd-2345 "))
        assertEquals("ABCD2345", PairingCode.parse(PairingCode.qrPayload("ABCD2345")))
        assertEquals("ABCD-2345", PairingCode.display("ABCD2345"))
    }

    @Test fun rejectsInvalidCodes() {
        assertNull(PairingCode.parse("ABC"))
        assertNull(PairingCode.parse("ABCD0000"))
        assertNull(PairingCode.parse("https://example.com"))
        assertNull(PairingCode.parse("ABCD/345"))
    }

    @Test fun backoffDoublesAndCaps() {
        val policy = ReconnectPolicy()
        assertEquals(listOf(1000L, 2000, 4000, 8000, 16000, 30000, 30000),
            List(7) { policy.nextDelayMillis() })
        policy.reset()
        assertEquals(1000L, policy.nextDelayMillis())
    }
}
