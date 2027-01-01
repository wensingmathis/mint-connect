package com.mintconnect.app

import com.mintconnect.app.protocol.Crypto
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/** JSSE transport: TLS is negotiated immediately, never upgraded from plaintext. */
object TlsTransport {
    private const val HANDSHAKE_TIMEOUT_MS = 15_000

    fun createClient(
        raw: Socket,
        identity: Identity,
        store: DeviceStore,
        expectedPeerId: String,
    ): SSLSocket {
        val context = sslContext(identity, store, expectedPeerId)
        val socket = context.socketFactory.createSocket(
            raw, raw.inetAddress.hostAddress, raw.port, true,
        ) as SSLSocket
        configure(socket)
        socket.useClientMode = true
        socket.soTimeout = HANDSHAKE_TIMEOUT_MS
        try {
            socket.startHandshake()
            validatePeer(socket, expectedPeerId, store)
            socket.soTimeout = 0
            return socket
        } catch (error: Exception) {
            runCatching { socket.close() }
            runCatching { raw.close() }
            throw error
        }
    }

    fun createServer(identity: Identity, store: DeviceStore, port: Int): SSLServerSocket {
        val context = sslContext(identity, store, null)
        val server = context.serverSocketFactory.createServerSocket() as SSLServerSocket
        configure(server)
        server.reuseAddress = true
        server.needClientAuth = true
        server.bind(InetSocketAddress(port))
        return server
    }

    fun acceptRaw(server: SSLServerSocket): SSLSocket {
        val socket = server.accept() as SSLSocket
        configure(socket)
        socket.useClientMode = false
        socket.needClientAuth = true
        return socket
    }

    fun handshakeServer(socket: SSLSocket): SSLSocket {
        socket.soTimeout = HANDSHAKE_TIMEOUT_MS
        try {
            socket.startHandshake()
            // The encrypted identity packet determines the peer id. If its CN is
            // known and paired, the trust manager has already enforced the pin.
            validatePeer(socket, null, null)
            socket.soTimeout = 0
            return socket
        } catch (error: Exception) {
            runCatching { socket.close() }
            throw error
        }
    }

    fun accept(server: SSLServerSocket): SSLSocket = handshakeServer(acceptRaw(server))

    private fun configure(socket: SSLSocket) {
        val protocols = listOf("TLSv1.3", "TLSv1.2").filter { it in socket.supportedProtocols }
        if (protocols.isEmpty()) throw CertificateException("TLS 1.2 ou supérieur requis")
        socket.enabledProtocols = protocols.toTypedArray()
    }

    private fun configure(server: SSLServerSocket) {
        val protocols = listOf("TLSv1.3", "TLSv1.2").filter { it in server.supportedProtocols }
        if (protocols.isEmpty()) throw CertificateException("TLS 1.2 ou supérieur requis")
        server.enabledProtocols = protocols.toTypedArray()
    }

    private fun sslContext(identity: Identity, store: DeviceStore, expectedPeerId: String?): SSLContext {
        val random = SecureRandom()
        val password = CharArray(32) { ('A'.code + random.nextInt(26)).toChar() }
        val keyStore = KeyStore.getInstance("PKCS12")
        keyStore.load(null, null)
        keyStore.setKeyEntry("mint-connect", identity.privateKey, password, arrayOf(identity.certificate))
        val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        keyManagers.init(keyStore, password)
        val trustManager = PinningTrustManager(store, expectedPeerId)
        return SSLContext.getInstance("TLS").apply {
            init(keyManagers.keyManagers, arrayOf<TrustManager>(trustManager), SecureRandom())
        }
    }

    private fun validatePeer(socket: SSLSocket, expectedPeerId: String?, store: DeviceStore?) {
        val certificate = socket.session.peerCertificates
            .filterIsInstance<X509Certificate>().firstOrNull()
            ?: throw CertificateException("certificat pair absent")
        val commonName = Crypto.certificateCommonName(certificate)
        if (expectedPeerId != null && commonName != expectedPeerId) {
            throw CertificateException("CN du certificat différent du pair attendu")
        }
        val record = store?.get(expectedPeerId ?: commonName.orEmpty())
        if (record?.paired == true &&
            !Crypto.certificatesMatch(record.fingerprint, certificate.encoded)
        ) {
            throw CertificateException("empreinte du certificat ne correspond pas au pair associé")
        }
    }

    /**
     * TOFU is limited to a single self-signed leaf. Once a record is paired, its
     * SHA-256 certificate fingerprint is mandatory. Functional packets are also
     * gated by ConnectManager until the user completes pairing.
     */
    private class PinningTrustManager(
        private val store: DeviceStore,
        private val expectedPeerId: String?,
    ) : X509TrustManager {
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) =
            check(chain)

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
            check(chain)

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

        private fun check(chain: Array<out X509Certificate>?) {
            if (chain.isNullOrEmpty() || chain.size != 1) {
                throw CertificateException("seul un certificat auto-signé feuille est accepté")
            }
            val certificate = chain[0]
            try {
                certificate.checkValidity()
                certificate.verify(certificate.publicKey)
            } catch (error: Exception) {
                throw CertificateException("certificat auto-signé invalide", error)
            }
            val commonName = Crypto.certificateCommonName(certificate)
            if (expectedPeerId != null && commonName != expectedPeerId) {
                throw CertificateException("CN du certificat différent du pair attendu")
            }
            val record = store.get(expectedPeerId ?: commonName.orEmpty())
            if (record?.paired == true &&
                !Crypto.certificatesMatch(record.fingerprint, certificate.encoded)
            ) {
                throw CertificateException("empreinte du certificat ne correspond pas au pair associé")
            }
        }
    }
}
