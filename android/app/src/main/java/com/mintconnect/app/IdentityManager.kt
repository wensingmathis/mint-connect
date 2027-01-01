package com.mintconnect.app

import com.mintconnect.app.protocol.Crypto
import com.mintconnect.app.protocol.Protocol
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayInputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.Date

class IdentityException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

data class Identity(
    val deviceId: String,
    val name: String,
    val deviceType: String,
    val privateKey: PrivateKey,
    val certificate: X509Certificate,
) {
    val certificateDer: ByteArray get() = certificate.encoded
    val fingerprint: String get() = Crypto.certificateFingerprint(certificateDer)
    val publicKeyBytes: ByteArray get() = Crypto.publicKeyBytes(certificate)
}

/** Generates or reloads the installation identity in app-private storage. */
class IdentityManager(
    private val directory: File,
    private val defaultName: String = "Android",
    private val defaultDeviceType: String = "phone",
) {
    private val keyFile = File(directory, "identity.key")
    private val certFile = File(directory, "identity.crt")
    private val metadataFile = File(directory, "identity.json")
    private var cached: Identity? = null

    @Synchronized
    fun loadOrCreate(): Identity {
        cached?.let { return it }
        if (!directory.exists() && !directory.mkdirs()) {
            throw IdentityException("impossible de créer le dossier d'identité")
        }
        restrictDirectory(directory)
        val result = if (keyFile.exists() && certFile.exists()) {
            loadExisting()
        } else if (keyFile.exists() || certFile.exists()) {
            throw IdentityException("identité incomplète ; restaurer la sauvegarde ou la réinitialiser")
        } else {
            createNew()
        }
        cached = result
        return result
    }

    private fun loadExisting(): Identity = try {
        val keySpec = PKCS8EncodedKeySpec(readPem(keyFile, "PRIVATE KEY"))
        val privateKey = KeyFactory.getInstance("RSA").generatePrivate(keySpec)
        val certificate = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(readPem(certFile, "CERTIFICATE"))) as X509Certificate
        val deviceId = Crypto.certificateCommonName(certificate)
        if (!Protocol.validDeviceId(deviceId)) throw IdentityException("identifiant du certificat invalide")
        val metadata: Map<*, *> = if (metadataFile.exists()) {
            com.mintconnect.app.protocol.Json.parse(metadataFile.readText(Charsets.UTF_8)) as? Map<*, *>
                ?: emptyMap<Any, Any>()
        } else emptyMap<Any, Any>()
        val name = Protocol.sanitizeDeviceName(metadata["name"], defaultName)
        val type = metadata["deviceType"] as? String ?: defaultDeviceType
        Identity(deviceId as String, name, type, privateKey, certificate)
    } catch (error: IdentityException) {
        throw error
    } catch (error: Exception) {
        throw IdentityException("identité existante illisible", error)
    }

    private fun createNew(): Identity = try {
        val random = SecureRandom()
        val generator = KeyPairGenerator.getInstance("RSA")
        generator.initialize(2048, random)
        val keyPair = generator.generateKeyPair()
        val deviceId = Protocol.newDeviceId()
        val now = System.currentTimeMillis()
        val subject = X500Name("CN=$deviceId")
        val builder = JcaX509v3CertificateBuilder(
            subject,
            BigInteger(159, random).add(BigInteger.ONE),
            Date(now - 24L * 60L * 60L * 1000L),
            Date(now + 3650L * 24L * 60L * 60L * 1000L),
            subject,
            keyPair.public,
        )
        builder.addExtension(Extension.basicConstraints, true, BasicConstraints(false))
        val provider = bouncyCastleProvider()
        val signer = JcaContentSignerBuilder("SHA256withRSA").setProvider(provider).build(keyPair.private)
        val certificate = JcaX509CertificateConverter().setProvider(provider)
            .getCertificate(builder.build(signer))
        val name = Protocol.sanitizeDeviceName(defaultName, "Android")
        val identity = Identity(deviceId, name, defaultDeviceType, keyPair.private, certificate)
        writePem(keyFile, "PRIVATE KEY", keyPair.private.encoded)
        writePem(certFile, "CERTIFICATE", certificate.encoded)
        writeJsonAtomic(
            metadataFile,
            mapOf("deviceId" to deviceId, "name" to name, "deviceType" to defaultDeviceType),
        )
        identity
    } catch (error: Exception) {
        val detail = error.toString() + (error.cause?.let { " — cause : $it" } ?: "")
        throw IdentityException("impossible de générer l'identité RSA ($detail)", error)
    }

    // Android peut exposer un provider "BC" limité. Utiliser directement
    // l'instance embarquée évite ce conflit lors de la signature X.509.
    private fun bouncyCastleProvider() = BouncyCastleProvider()

    private fun writePem(file: File, label: String, der: ByteArray) {
        val encoded = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der)
        file.writeText("-----BEGIN $label-----\n$encoded\n-----END $label-----\n", Charsets.US_ASCII)
        restrictFile(file)
    }

    private fun readPem(file: File, label: String): ByteArray {
        val text = file.readText(Charsets.US_ASCII)
        val pattern = Regex("-----BEGIN $label-----(.*?)-----END $label-----", RegexOption.DOT_MATCHES_ALL)
        val body = pattern.find(text)?.groupValues?.get(1)
            ?: throw IdentityException("PEM $label absent")
        return Base64.getDecoder().decode(body.filter { !it.isWhitespace() })
    }

    private fun restrictDirectory(file: File) {
        file.setReadable(false, false)
        file.setWritable(false, false)
        file.setExecutable(false, false)
        file.setReadable(true, true)
        file.setWritable(true, true)
        file.setExecutable(true, true)
    }

    private fun restrictFile(file: File) {
        file.setReadable(false, false)
        file.setWritable(false, false)
        file.setExecutable(false, false)
        file.setReadable(true, true)
        file.setWritable(true, true)
    }
}
