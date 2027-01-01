package com.mintconnect.app.protocol

import java.security.MessageDigest
import java.security.PublicKey
import java.security.cert.X509Certificate
import javax.security.auth.x500.X500Principal

object Crypto {
    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    fun hex(data: ByteArray): String = data.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    fun certificateFingerprint(certificateDer: ByteArray): String = hex(sha256(certificateDer))

    fun certificatesMatch(storedFingerprint: String, certificateDer: ByteArray): Boolean {
        if (storedFingerprint.length != 64) return false
        val expected = storedFingerprint.lowercase().toByteArray(Charsets.US_ASCII)
        val actual = certificateFingerprint(certificateDer).toByteArray(Charsets.US_ASCII)
        return MessageDigest.isEqual(expected, actual)
    }

    /** X.509 SubjectPublicKeyInfo bytes, as used by the Python reference. */
    fun publicKeyBytes(key: PublicKey): ByteArray =
        key.encoded ?: throw ProtocolException("clé publique sans encodage X.509")

    fun publicKeyBytes(certificate: X509Certificate): ByteArray = publicKeyBytes(certificate.publicKey)

    /**
     * The short pairing code is SHA-256(sort(localSPKI, remoteSPKI) || timestamp)
     * truncated to eight hexadecimal characters. Sorting is unsigned bytewise.
     */
    fun verificationCode(localPublicKey: ByteArray, remotePublicKey: ByteArray, timestamp: Long): String {
        val first: ByteArray
        val second: ByteArray
        if (compareUnsigned(localPublicKey, remotePublicKey) <= 0) {
            first = localPublicKey
            second = remotePublicKey
        } else {
            first = remotePublicKey
            second = localPublicKey
        }
        val timestampBytes = timestamp.toString().toByteArray(Charsets.US_ASCII)
        val material = ByteArray(first.size + second.size + timestampBytes.size)
        var offset = 0
        for (bytes in listOf(first, second, timestampBytes)) {
            bytes.copyInto(material, offset)
            offset += bytes.size
        }
        return hex(sha256(material)).take(8)
    }

    fun verificationCode(localKey: PublicKey, remoteCertificate: X509Certificate, timestamp: Long): String =
        verificationCode(publicKeyBytes(localKey), publicKeyBytes(remoteCertificate), timestamp)

    fun certificateCommonName(certificate: X509Certificate): String? = try {
        val principal = certificate.subjectX500Principal.getName(X500Principal.RFC2253)
        // Device ids are restricted to alphanumeric, '_' and '-', so a CN
        // value cannot contain an escaped comma in this profile.
        Regex("(?:^|,)\\s*CN=([^,]*)", RegexOption.IGNORE_CASE)
            .find(principal)?.groupValues?.get(1)?.trim()
    } catch (_: Exception) {
        null
    }

    private fun compareUnsigned(left: ByteArray, right: ByteArray): Int {
        val common = minOf(left.size, right.size)
        for (index in 0 until common) {
            val a = left[index].toInt() and 0xff
            val b = right[index].toInt() and 0xff
            if (a != b) return a.compareTo(b)
        }
        return left.size.compareTo(right.size)
    }
}
