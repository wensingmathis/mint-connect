package com.mintconnect.app

import com.mintconnect.app.protocol.JsonObject
import com.mintconnect.app.protocol.PacketStream
import com.mintconnect.app.protocol.Protocol
import com.mintconnect.app.protocol.ProtocolException
import java.io.EOFException
import java.io.InputStream
import javax.net.ssl.SSLSocket

/** A single mutually authenticated TLS session and its ordered packet stream. */
class TlsConnection(
    val socket: SSLSocket,
    val address: String,
    var port: Int,
    val serverSide: Boolean,
) {
    val stream = PacketStream(socket.getInputStream())
    private val output = socket.getOutputStream()
    private val writeLock = Any()

    @Volatile
    var deviceId: String = ""

    @Volatile
    var peerName: String = "Appareil"

    @Volatile
    var peerType: String = "phone"

    val peerCertificateDer: ByteArray by lazy {
        socket.session.peerCertificates.filterIsInstance<java.security.cert.X509Certificate>()
            .firstOrNull()?.encoded ?: throw ProtocolException("certificat pair absent")
    }

    val peerFingerprint: String by lazy {
        com.mintconnect.app.protocol.Crypto.certificateFingerprint(peerCertificateDer)
    }

    val peerCommonName: String by lazy {
        val certificate = socket.session.peerCertificates.filterIsInstance<java.security.cert.X509Certificate>()
            .firstOrNull() ?: throw ProtocolException("certificat pair absent")
        com.mintconnect.app.protocol.Crypto.certificateCommonName(certificate)
            ?: throw ProtocolException("CN du certificat absent")
    }

    fun readPacket(): JsonObject = stream.readPacket()

    /**
     * Writes header and payload as one critical section. No other packet can be
     * interleaved between them on this TLS stream.
     */
    fun sendPacket(
        packet: JsonObject,
        payload: InputStream? = null,
        progress: ((sent: Long, total: Long) -> Unit)? = null,
    ) {
        val size = Protocol.payloadSizeOf(packet)
        if (size > 0 && payload == null) throw ProtocolException("payload binaire manquant")
        try {
            synchronized(writeLock) {
                output.write(Protocol.encodePacket(packet))
                output.flush()
                if (payload != null) {
                    var remaining = size
                    var sent = 0L
                    val buffer = ByteArray(65536)
                    while (remaining > 0) {
                        val count = payload.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                        if (count < 0) throw EOFException("fichier modifié pendant l'envoi")
                        if (count == 0) continue
                        output.write(buffer, 0, count)
                        remaining -= count
                        sent += count
                        progress?.invoke(sent, size)
                    }
                    output.flush()
                }
            }
        } catch (error: Exception) {
            // Un payload incomplet rend le prochain en-tête ambigu : fermer la
            // session plutôt que de laisser le reader consommer les mauvais octets.
            runCatching { socket.close() }
            throw error
        }
    }

    fun close() {
        runCatching { socket.close() }
    }
}
