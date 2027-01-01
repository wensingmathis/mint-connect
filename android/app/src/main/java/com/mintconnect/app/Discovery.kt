package com.mintconnect.app

import com.mintconnect.app.protocol.Protocol
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketException
import java.net.SocketTimeoutException

data class DiscoveredDevice(
    val deviceId: String,
    val name: String,
    val deviceType: String,
    val address: String,
    val port: Int,
    val protocolVersion: Int,
)

/** Local UDP discovery for Mint Connect 1; no external discovery service. */
class UdpDiscovery(
    private val identity: Identity,
    private val port: Int,
    private val tcpPort: Int,
    private val onDevice: (DiscoveredDevice) -> Unit,
) {
    @Volatile
    private var running = false
    private var socket: DatagramSocket? = null
    private var thread: Thread? = null

    val localPort: Int get() = socket?.localPort ?: port

    fun start() {
        if (running) return
        val datagram = DatagramSocket(null)
        datagram.reuseAddress = true
        datagram.broadcast = true
        datagram.bind(InetSocketAddress(port))
        datagram.soTimeout = 1000
        socket = datagram
        running = true
        thread = Thread({ runLoop() }, "mint-connect-discovery").apply {
            isDaemon = true
            start()
        }
    }

    fun announcement(): ByteArray {
        val body = linkedMapOf<String, Any?>(
            "deviceId" to identity.deviceId,
            "protocolVersion" to Protocol.PROTOCOL_VERSION,
            "tcpPort" to tcpPort,
            "deviceName" to identity.name,
            "deviceType" to identity.deviceType,
        )
        return Protocol.encodePacket(Protocol.makePacket("mintconnect.identity", body))
    }

    fun announceOnce() {
        val datagram = socket ?: return
        val payload = announcement()
        val targets = linkedSetOf<InetAddress>()
        runCatching { targets.add(InetAddress.getByName("255.255.255.255")) }
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (interfaces.hasMoreElements()) {
                val network = interfaces.nextElement()
                for (address in network.interfaceAddresses) {
                    address.broadcast?.let(targets::add)
                }
            }
        }
        for (target in targets) {
            runCatching {
                datagram.send(DatagramPacket(payload, payload.size, target, datagram.localPort))
            }
        }
    }

    private fun runLoop() {
        var nextAnnouncement = 0L
        while (running) {
            val now = System.currentTimeMillis()
            if (now >= nextAnnouncement) {
                announceOnce()
                nextAnnouncement = now + 5000L
            }
            val datagram = socket ?: break
            try {
                val buffer = ByteArray(65535)
                val received = DatagramPacket(buffer, buffer.size)
                datagram.receive(received)
                val packet = Protocol.decodePacket(buffer.copyOf(received.length))
                if (Protocol.typeOf(packet) != "mintconnect.identity") continue
                val body = Protocol.bodyOf(packet)
                val deviceId = body["deviceId"]
                val version = (body["protocolVersion"] as? Number)?.toInt()
                val tcp = (body["tcpPort"] as? Number)?.toInt()
                if (!Protocol.validDeviceId(deviceId) || deviceId == identity.deviceId ||
                    version != Protocol.PROTOCOL_VERSION || tcp == null || tcp !in 1..65535
                ) continue
                val device = DiscoveredDevice(
                    deviceId = deviceId as String,
                    name = Protocol.sanitizeDeviceName(body["deviceName"]),
                    deviceType = body["deviceType"] as? String ?: "phone",
                    address = received.address.hostAddress,
                    port = tcp,
                    protocolVersion = version,
                )
                onDevice(device)
            } catch (_: SocketTimeoutException) {
                // Periodic announcement continues.
            } catch (_: SocketException) {
                if (running) continue else break
            } catch (_: Exception) {
                // Malformed datagrams are ignored without stopping discovery.
            }
        }
    }

    fun stop() {
        running = false
        runCatching { socket?.close() }
        socket = null
        val current = thread
        if (current != null && current !== Thread.currentThread()) {
            runCatching { current.join(2000) }
        }
        thread = null
    }
}
