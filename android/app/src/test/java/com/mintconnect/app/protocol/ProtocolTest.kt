package com.mintconnect.app.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

class ProtocolTest {
    @Test
    fun unicodePacketRoundTrip() {
        val packet = Protocol.makePacket(
            "mintconnect.clipboard",
            linkedMapOf("content" to "Bonjour ☕", "timestamp" to 42L),
            7L,
        )
        val decoded = Protocol.decodePacket(Protocol.encodePacket(packet))
        assertEquals(7L, decoded["id"])
        assertEquals("mintconnect.clipboard", decoded["type"])
        assertEquals("Bonjour ☕", Protocol.bodyOf(decoded)["content"])
        assertTrue(Protocol.encodePacket(packet).last() == '\n'.code.toByte())
    }

    @Test
    fun invalidPacketsAreRejected() {
        assertProtocolError { Protocol.makePacket("kdeconnect.ping") }
        assertProtocolError { Protocol.makePacket("mintconnect.file", payloadSize = -1L) }
        assertProtocolError {
            Protocol.encodePacket(Protocol.makePacket("mintconnect.file").toMutableMap().apply {
                this["payloadSize"] = 2L
                this["payloadTransferInfo"] = mapOf("channel" to "other")
            })
        }
        assertProtocolError { Protocol.decodePacket(byteArrayOf(0xc3.toByte(), 0x28)) }
    }

    @Test
    fun streamPreservesPayloadAndFollowingHeader() {
        val first = Protocol.makePacket("mintconnect.file", mapOf("filename" to "a.txt"), payloadSize = 5L)
        val second = Protocol.makePacket("mintconnect.ping", mapOf("message" to "after"), 2L)
        val wire = Protocol.encodePacket(first) + "hello".toByteArray() + Protocol.encodePacket(second)
        val stream = PacketStream(ChunkedInputStream(wire, 3))
        assertEquals(first["type"], stream.readPacket()["type"])
        assertArrayEquals("hello".toByteArray(), stream.readExact(5))
        assertEquals("mintconnect.ping", stream.readPacket()["type"])
    }

    @Test
    fun streamHandlesReadAheadWithoutLosingBytes() {
        val first = Protocol.makePacket("mintconnect.file", payloadSize = 3L)
        val second = Protocol.makePacket("mintconnect.ping", packetId = 9L)
        val wire = Protocol.encodePacket(first) + byteArrayOf(1, 2, 3) + Protocol.encodePacket(second)
        val stream = PacketStream(ByteArrayInputStream(wire))
        stream.readPacket()
        assertArrayEquals(byteArrayOf(1, 2, 3), stream.readExact(3))
        assertEquals(9L, stream.readPacket()["id"])
    }

    @Test
    fun filenamesAndNamesFollowProfile() {
        assertEquals("photo.jpg", Protocol.safeFilename("photo.jpg"))
        for (name in listOf("../secret", "a/b", "a\\b", "a..b", "bad\u0000name", "bad\nname")) {
            assertProtocolError { Protocol.safeFilename(name) }
        }
        assertEquals("badname", Protocol.sanitizeDeviceName("bad\"name:;"))
        assertTrue(Protocol.sanitizeDeviceName("x".repeat(100)).length <= 32)
        assertTrue(Protocol.validDeviceId("a".repeat(32)))
        assertFalse(Protocol.validDeviceId("short"))
    }

    private fun assertProtocolError(block: () -> Unit) {
        try {
            block()
            fail("ProtocolException attendue")
        } catch (_: ProtocolException) {
            // expected
        }
    }

    private class ChunkedInputStream(
        private val bytes: ByteArray,
        private val chunk: Int,
    ) : InputStream() {
        private var offset = 0

        override fun read(): Int = if (offset < bytes.size) bytes[offset++].toInt() and 0xff else -1

        override fun read(target: ByteArray, start: Int, length: Int): Int {
            if (offset >= bytes.size) return -1
            val count = minOf(chunk, length, bytes.size - offset)
            bytes.copyInto(target, start, offset, offset + count)
            offset += count
            return count
        }
    }
}
