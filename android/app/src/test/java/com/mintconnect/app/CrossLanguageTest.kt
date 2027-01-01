package com.mintconnect.app

import com.mintconnect.app.protocol.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** Test optionnel : activez MINT_CONNECT_CROSS_LANGUAGE=1 et fournissez Python crypto. */
class CrossLanguageTest {
    @Test(timeout = 30_000)
    fun pythonAndKotlinExchangeIdentityPairPingAndClipboard() {
        assumeTrue("test croisé désactivé", System.getenv("MINT_CONNECT_CROSS_LANGUAGE") == "1")
        val root = File(System.getenv("MINT_CONNECT_ROOT") ?: File("..").absolutePath).canonicalFile
        val temporary = Files.createTempDirectory("mint-connect-cross-").toFile()
        val javaIdentity = IdentityManager(File(temporary, "java-identity"), "Java PC", "desktop").loadOrCreate()
        val javaStore = DeviceStore(File(temporary, "java-devices.json"))
        val server = TlsTransport.createServer(javaIdentity, javaStore, 0)
        val python = ProcessBuilder(
            System.getenv("MINT_CONNECT_PYTHON") ?: "python3",
            File(root, "linux/tests/cross_peer.py").absolutePath,
            "--port", server.localPort.toString(),
            "--peer-id", javaIdentity.deviceId,
            "--config", File(temporary, "python").absolutePath,
        ).redirectErrorStream(true)
        val environment = python.environment()
        environment["PYTHONPATH"] = listOfNotNull(
            File(root, "linux").absolutePath,
            environment["PYTHONPATH"],
        ).joinToString(File.pathSeparator)
        val process = python.start()
        var connection: TlsConnection? = null
        try {
            val socket = TlsTransport.handshakeServer(TlsTransport.acceptRaw(server))
            connection = TlsConnection(socket, "127.0.0.1", socket.port, true)
            connection.sendPacket(Protocol.makePacket("mintconnect.identity", mapOf(
                "deviceId" to javaIdentity.deviceId,
                "protocolVersion" to 1,
                "deviceName" to javaIdentity.name,
                "deviceType" to javaIdentity.deviceType,
                "tcpPort" to server.localPort,
                "incomingCapabilities" to emptyList<String>(),
                "outgoingCapabilities" to emptyList<String>(),
            ), 1))
            val remote = connection.readPacket()
            assertEquals("mintconnect.identity", Protocol.typeOf(remote))
            val body = Protocol.bodyOf(remote)
            val remoteId = body["deviceId"] as String
            assertTrue("les deux identités doivent être distinctes", remoteId != javaIdentity.deviceId)
            assertEquals(remoteId, connection.peerCommonName)
            connection.deviceId = remoteId
            connection.peerName = Protocol.sanitizeDeviceName(body["deviceName"])
            connection.peerType = body["deviceType"] as? String ?: "phone"

            val pair = connection.readPacket()
            assertEquals("mintconnect.pair", Protocol.typeOf(pair))
            val pairBody = Protocol.bodyOf(pair)
            assertEquals(true, pairBody["pair"])
            val timestamp = (pairBody["timestamp"] as Number).toLong()
            connection.sendPacket(Protocol.makePacket("mintconnect.pair", mapOf(
                "pair" to true, "timestamp" to timestamp, "response" to true,
            ), 2))
            val finalConfirmation = connection.readPacket()
            assertEquals("mintconnect.pair", Protocol.typeOf(finalConfirmation))
            assertEquals(true, Protocol.bodyOf(finalConfirmation)["confirmed"])
            assertEquals(timestamp, (Protocol.bodyOf(finalConfirmation)["timestamp"] as Number).toLong())
            javaStore.markPaired(remoteId, connection.peerName, connection.peerType,
                connection.peerFingerprint, address = "127.0.0.1", port = connection.port)

            val ping = connection.readPacket()
            assertEquals("mintconnect.ping", Protocol.typeOf(ping))
            assertEquals("cross", Protocol.bodyOf(ping)["message"])
            connection.sendPacket(Protocol.makePacket("mintconnect.ping", mapOf(
                "message" to "cross", "reply" to true,
            ), 3))
            val clipboard = connection.readPacket()
            assertEquals("mintconnect.clipboard", Protocol.typeOf(clipboard))
            assertEquals("croisé Linux ↔ Kotlin", Protocol.bodyOf(clipboard)["content"])
            val payload = "fichier croisé Linux ↔ Kotlin".toByteArray(Charsets.UTF_8)
            val transferId = "cross-file-1"
            connection.sendPacket(
                Protocol.makePacket(
                    "mintconnect.file",
                    mapOf(
                        "transferId" to transferId,
                        "filename" to "croise.txt",
                        "size" to payload.size.toLong(),
                        "sha256" to com.mintconnect.app.protocol.Crypto.hex(
                            com.mintconnect.app.protocol.Crypto.sha256(payload),
                        ),
                        "index" to 0,
                        "count" to 1,
                    ),
                    5,
                    payload.size.toLong(),
                ),
                ByteArrayInputStream(payload),
            )
            val fileResult = connection.readPacket()
            assertEquals("mintconnect.file.result", Protocol.typeOf(fileResult))
            assertEquals(true, Protocol.bodyOf(fileResult)["success"])
            assertEquals(transferId, Protocol.bodyOf(fileResult)["transferId"])
            connection.sendPacket(Protocol.makePacket("mintconnect.ping", mapOf(
                "message" to "done", "reply" to true,
            ), 6))

            assertTrue("le pair Python doit se terminer", process.waitFor(15, TimeUnit.SECONDS))
            assertEquals(0, process.exitValue())
            assertTrue(process.inputStream.bufferedReader().readText().contains("CROSS_PEER_OK"))
        } finally {
            connection?.close()
            runCatching { server.close() }
            process.destroyForcibly()
            temporary.deleteRecursively()
        }
    }
}
