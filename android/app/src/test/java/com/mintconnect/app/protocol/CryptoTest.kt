package com.mintconnect.app.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CryptoTest {
    @Test
    fun verificationCodeMatchesIndependentVector() {
        val local = byteArrayOf(1, 2, 3)
        val remote = byteArrayOf(4, 5, 6)
        assertEquals("50e3cc60", Crypto.verificationCode(local, remote, 123L))
        assertEquals("50e3cc60", Crypto.verificationCode(remote, local, 123L))
    }

    @Test
    fun verificationCodeUsesUnsignedByteOrdering() {
        val local = ByteArray(19) { (it + 1).toByte() }
        val remote = ByteArray(20) { (it + 200).toByte() }
        assertEquals("5c464d25", Crypto.verificationCode(local, remote, 1_700_000_000L))
    }

    @Test
    fun certificateFingerprintIsSha256Hex() {
        val fingerprint = Crypto.certificateFingerprint(byteArrayOf(1, 2, 3))
        assertEquals(64, fingerprint.length)
        assertTrue(Crypto.certificatesMatch(fingerprint.uppercase(), byteArrayOf(1, 2, 3)))
        assertFalse(Crypto.certificatesMatch("00".repeat(32), byteArrayOf(1, 2, 3)))
    }
}
