package com.mintconnect.app.protocol

import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.SecureRandom

open class ProtocolException(message: String, cause: Throwable? = null) : Exception(message, cause)

typealias JsonObject = Map<String, Any?>

/** Codec and validation for the Mint Connect 1 wire profile. */
object Protocol {
    const val PROTOCOL_VERSION: Int = 1
    const val MAX_HEADER_BYTES: Int = 1024 * 1024
    const val MAX_PAYLOAD_BYTES: Long = 2L * 1024L * 1024L * 1024L
    const val UDP_PORT: Int = 1716
    const val TCP_PORT: Int = 1716

    val CAPABILITIES: List<String> = listOf(
        "mintconnect.ping",
        "mintconnect.battery",
        "mintconnect.clipboard",
        "mintconnect.notification",
        "mintconnect.media",
        "mintconnect.media.request",
        "mintconnect.remote",
        "mintconnect.file",
        "mintconnect.find_phone",
        "mintconnect.volume",
        "mintconnect.command",
    )

    private val deviceIdPattern = Regex("^[a-zA-Z0-9_-]{32,38}$")
    private val packetTypePattern = Regex("^mintconnect(?:\\.[a-z_]+)+$")
    private val forbiddenNameCharacters = setOf(
        '"', '\'', ',', ';', ':', '.', '!', '?', '(', ')', '[', ']', '<', '>',
    )

    fun newDeviceId(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }

    fun validDeviceId(value: Any?): Boolean = value is String && deviceIdPattern.matches(value)

    fun sanitizeDeviceName(value: Any?, fallback: String = "Appareil"): String {
        if (value !is String) return fallback
        val cleaned = buildString {
            for (char in value) {
                if (char !in forbiddenNameCharacters && !char.isISOControl() &&
                    char != '\r' && char != '\n' && char != '\t'
                ) {
                    append(char)
                }
            }
        }
        val normalized = cleaned.split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
            .joinToString(" ")
            .take(32)
            .trim()
        return normalized.ifEmpty { fallback }
    }

    /** Returns a basename or rejects a path/traversal/control-character name. */
    fun safeFilename(value: Any?): String {
        if (value !is String || value.isEmpty() || value.length > 255) {
            throw ProtocolException("nom de fichier invalide")
        }
        if (value.contains('\u0000') || value.contains('/') || value.contains('\\') || value.contains("..")) {
            throw ProtocolException("chemin de fichier refusé")
        }
        if (value.any { it.code < 32 || it.code == 127 }) {
            throw ProtocolException("caractère de contrôle dans le nom de fichier")
        }
        val result = value.trim()
        if (result.isEmpty() || result == "." || result == "..") {
            throw ProtocolException("nom de fichier vide")
        }
        return result
    }

    fun validatePacket(packet: Any?): JsonObject {
        if (packet !is Map<*, *>) throw ProtocolException("le paquet doit être un objet JSON")
        val result = LinkedHashMap<String, Any?>()
        for ((key, value) in packet) {
            if (key !is String) throw ProtocolException("clé de paquet non textuelle")
            result[key] = value
        }
        val id = result["id"]
        if (!isInteger(id) || (id as Number).toLong() < 0) {
            throw ProtocolException("identifiant de paquet invalide")
        }
        val type = result["type"]
        if (type !is String || !packetTypePattern.matches(type)) {
            throw ProtocolException("type de paquet invalide")
        }
        if (result["body"] !is Map<*, *>) throw ProtocolException("body doit être un objet")
        if (result.containsKey("payloadSize")) {
            val size = result["payloadSize"]
            if (!isInteger(size)) throw ProtocolException("taille de payload invalide")
            val longSize = (size as Number).toLong()
            if (longSize < 0 || longSize > MAX_PAYLOAD_BYTES) {
                throw ProtocolException("taille de payload invalide")
            }
            val info = result["payloadTransferInfo"] as? Map<*, *>
            if (info?.get("channel") != "main") throw ProtocolException("canal de payload invalide")
        }
        return result
    }

    private fun isInteger(value: Any?): Boolean =
        value is Byte || value is Short || value is Int || value is Long

    fun makePacket(
        packetType: String,
        body: JsonObject = emptyMap(),
        packetId: Long = 0,
        payloadSize: Long? = null,
    ): JsonObject {
        val packet = LinkedHashMap<String, Any?>()
        packet["id"] = packetId
        packet["type"] = packetType
        packet["body"] = body
        if (payloadSize != null) {
            packet["payloadSize"] = payloadSize
            packet["payloadTransferInfo"] = mapOf("channel" to "main")
        }
        return validatePacket(packet)
    }

    fun encodePacket(packet: JsonObject): ByteArray {
        val valid = validatePacket(packet)
        val json = Json.stringify(valid).toByteArray(Charsets.UTF_8)
        if (json.size + 1 > MAX_HEADER_BYTES) throw ProtocolException("en-tête de paquet trop volumineux")
        return json + '\n'.code.toByte()
    }

    fun decodePacket(raw: ByteArray): JsonObject {
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(raw))
                .toString()
        } catch (error: CharacterCodingException) {
            throw ProtocolException("paquet non UTF-8", error)
        }
        return decodePacket(text)
    }

    fun decodePacket(raw: String): JsonObject = validatePacket(Json.parse(raw))

    @Suppress("UNCHECKED_CAST")
    fun bodyOf(packet: JsonObject): JsonObject = packet["body"] as JsonObject

    fun typeOf(packet: JsonObject): String = packet["type"] as String

    fun payloadSizeOf(packet: JsonObject): Long = (packet["payloadSize"] as? Number)?.toLong() ?: 0L
}

/**
 * Incremental newline-delimited packet reader. The payload is never consumed by
 * readPacket(); the caller must copy/discard exactly payloadSize bytes before the
 * next header, just as in the Linux PacketStream.
 */
class PacketStream(private val input: InputStream) {
    private var buffer = ByteArray(0)

    fun readPacket(): JsonObject {
        while (true) {
            val newline = buffer.indexOf('\n'.code.toByte())
            if (newline >= 0) {
                if (newline > Protocol.MAX_HEADER_BYTES) {
                    throw ProtocolException("en-tête de paquet trop volumineux")
                }
                val raw = buffer.copyOf(newline)
                buffer = buffer.copyOfRange(newline + 1, buffer.size)
                return Protocol.decodePacket(raw)
            }
            if (buffer.size > Protocol.MAX_HEADER_BYTES) {
                throw ProtocolException("en-tête de paquet trop volumineux")
            }
            if (!fill()) throw EOFException("flux fermé")
        }
    }

    fun readExact(size: Int): ByteArray {
        if (size < 0 || size.toLong() > Protocol.MAX_PAYLOAD_BYTES) {
            throw ProtocolException("taille de lecture invalide")
        }
        val output = java.io.ByteArrayOutputStream(size)
        copyExact(size.toLong()) { output.write(it) }
        return output.toByteArray()
    }

    fun copyExact(size: Long, write: (ByteArray) -> Unit) {
        if (size < 0 || size > Protocol.MAX_PAYLOAD_BYTES) {
            throw ProtocolException("taille de payload invalide")
        }
        var remaining = size
        while (remaining > 0) {
            if (buffer.isEmpty() && !fill()) throw EOFException("payload incomplet")
            val count = minOf(remaining, buffer.size.toLong(), 65536L).toInt()
            val chunk = buffer.copyOf(count)
            buffer = buffer.copyOfRange(count, buffer.size)
            write(chunk)
            remaining -= count
        }
    }

    fun discardExact(size: Long) = copyExact(size) { }

    private fun fill(): Boolean {
        while (true) {
            val chunk = ByteArray(65536)
            val count = input.read(chunk)
            if (count < 0) return false
            if (count == 0) continue
            if (count != chunk.size) {
                buffer += chunk.copyOf(count)
            } else {
                buffer += chunk
            }
            return true
        }
    }
}
