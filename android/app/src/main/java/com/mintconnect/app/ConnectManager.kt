package com.mintconnect.app

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Looper
import com.mintconnect.app.protocol.Crypto
import com.mintconnect.app.protocol.JsonObject
import com.mintconnect.app.protocol.Protocol
import com.mintconnect.app.protocol.ProtocolException
import java.io.EOFException
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

data class ConnectEvent(
    val name: String,
    val data: Map<String, Any?> = emptyMap(),
)

private data class PendingPair(val timestamp: Long, val connection: TlsConnection)

/**
 * Owns all local network sessions. It deliberately has no cloud, account or
 * arbitrary-command execution component.
 */
class ConnectManager(context: Context) {
    private val appContext = context.applicationContext

    val identity: Identity by lazy {
        IdentityManager(
            File(appContext.filesDir, "identity"),
            Build.MODEL ?: "Android",
            "phone",
        ).loadOrCreate()
    }
    val store = DeviceStore(File(appContext.filesDir, "devices.json"))
    val settings = SettingsStore(File(appContext.filesDir, "settings.json"))
    private val adapter = AndroidDeviceAdapter(appContext)

    private val executor = Executors.newCachedThreadPool()
    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    private val listeners = CopyOnWriteArrayList<(ConnectEvent) -> Unit>()
    private val connections = ConcurrentHashMap<String, TlsConnection>()
    private val connecting = ConcurrentHashMap.newKeySet<String>()
    private val pendingPairs = ConcurrentHashMap<String, Long>()
    private val incomingPairs = ConcurrentHashMap<String, PendingPair>()
    private val acceptedPairs = ConcurrentHashMap<String, PendingPair>()
    private val confirmedPairs = ConcurrentHashMap.newKeySet<String>()
    private val pendingResponses = ConcurrentHashMap<String, Long>()
    private val reconnectTasks = ConcurrentHashMap<String, ScheduledFuture<*>>()
    private val reconnectAttempts = ConcurrentHashMap<String, Int>()
    private val clipboardTimes = ConcurrentHashMap<String, Long>()
    private val packetCounter = AtomicLong(0)

    @Volatile
    private var running = false

    @Volatile
    private var serverSocket: SSLServerSocket? = null

    @Volatile
    private var discovery: UdpDiscovery? = null

    @Volatile
    var tcpPort: Int = settings.tcpPort
        private set

    @Volatile
    var udpPort: Int = settings.udpPort
        private set

    @Volatile
    var clipboardSuppressionUntil: Long = 0L
        private set

    fun shouldSuppressClipboard(): Boolean = System.currentTimeMillis() < clipboardSuppressionUntil

    fun addListener(listener: (ConnectEvent) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (ConnectEvent) -> Unit) {
        listeners.remove(listener)
    }

    fun devices(): List<DeviceRecord> = store.all()

    fun device(deviceId: String): DeviceRecord? = store.get(deviceId)

    fun isConnected(deviceId: String): Boolean = connections.containsKey(deviceId)

    fun start() {
        if (running) return
        running = true
        executor.execute {
            try {
                val server = TlsTransport.createServer(
                    identity, store, settings.tcpPort.coerceIn(0, 65535),
                )
                server.soTimeout = 1000
                serverSocket = server
                tcpPort = server.localPort
                if (settings.discoveryEnabled) {
                    val requestedUdpPort = settings.udpPort
                    if (requestedUdpPort in 1..65535) {
                        val udp = UdpDiscovery(identity, requestedUdpPort, tcpPort, ::onDiscovered)
                        udp.start()
                        discovery = udp
                        udpPort = udp.localPort
                    }
                }
                emit("started", mapOf("tcpPort" to tcpPort, "udpPort" to udpPort))
                acceptLoop(server)
            } catch (error: Exception) {
                if (running) emit("error", mapOf("error" to error.message, "cause" to error.javaClass.simpleName))
                running = false
                runCatching { serverSocket?.close() }
                serverSocket = null
            }
        }
    }

    fun stop() {
        if (!running && connections.isEmpty()) return
        running = false
        runCatching { discovery?.stop() }
        discovery = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        for (connection in connections.values) connection.close()
        connections.clear()
        for (task in reconnectTasks.values) task.cancel(false)
        reconnectTasks.clear()
        scheduler.shutdownNow()
        executor.shutdownNow()
        emit("stopped")
    }

    private fun acceptLoop(server: SSLServerSocket) {
        while (running) {
            try {
                val socket = TlsTransport.acceptRaw(server)
                executor.execute { handleIncoming(socket) }
            } catch (_: SocketTimeoutException) {
                // Allow stop() to be observed.
            } catch (error: Exception) {
                if (running) emit("error", mapOf("error" to error.message, "cause" to error.javaClass.simpleName))
                break
            }
        }
    }

    private fun handleIncoming(socket: SSLSocket) {
        try {
            val tls = TlsTransport.handshakeServer(socket)
            val connection = TlsConnection(
                tls,
                socket.inetAddress.hostAddress,
                socket.port,
                true,
            )
            runConnection(connection)
        } catch (error: Exception) {
            runCatching { socket.close() }
            if (running) {
                emit("connection_error", mapOf("address" to socket.inetAddress.hostAddress, "error" to error.message))
            }
        }
    }

    fun connect(deviceId: String) {
        val record = store.get(deviceId) ?: return
        if (record.address.isNotEmpty()) connectTo(deviceId, record.address, record.port)
    }

    fun connectTo(deviceId: String, address: String, port: Int) {
        if (!Protocol.validDeviceId(deviceId) || deviceId == identity.deviceId ||
            address.isBlank() || port !in 1..65535
        ) {
            emit("connection_error", mapOf("deviceId" to deviceId, "error" to "destination invalide"))
            return
        }
        if (connections.containsKey(deviceId) || !connecting.add(deviceId)) return
        executor.execute {
            var raw: Socket? = null
            try {
                raw = Socket()
                raw.connect(InetSocketAddress(address, port), 10_000)
                val tls = TlsTransport.createClient(raw, identity, store, deviceId)
                val connection = TlsConnection(tls, address, port, false)
                connection.deviceId = deviceId
                runConnection(connection)
            } catch (error: Exception) {
                runCatching { raw?.close() }
                if (running) {
                    emit("connection_error", mapOf("deviceId" to deviceId, "error" to error.message))
                }
            } finally {
                connecting.remove(deviceId)
                // connectTo est asynchrone : replanifier uniquement après la
                // sortie de connecting, sinon le scheduler perd le backoff.
                if (running && !connections.containsKey(deviceId) && settings.autoReconnect &&
                    store.get(deviceId)?.paired == true
                ) {
                    scheduleReconnect(deviceId)
                }
            }
        }
    }

    private fun onDiscovered(device: DiscoveredDevice) {
        if (!running || device.deviceId == identity.deviceId) return
        val old = store.get(device.deviceId)
        store.upsert(
            DeviceRecord(
                deviceId = device.deviceId,
                name = device.name,
                deviceType = device.deviceType,
                fingerprint = old?.fingerprint.orEmpty(),
                paired = old?.paired == true,
                capabilities = old?.capabilities.orEmpty(),
                address = device.address,
                port = device.port,
                lastSeen = System.currentTimeMillis(),
            ),
        )
        val saved = store.get(device.deviceId)
        emit("discovered", mapOf("device" to saved?.toMap()))
        if (!connections.containsKey(device.deviceId) && !connecting.contains(device.deviceId)) {
            connectTo(device.deviceId, device.address, device.port)
        }
    }

    private fun identityBody(target: String? = null): JsonObject {
        val body = linkedMapOf<String, Any?>(
            "deviceId" to identity.deviceId,
            "protocolVersion" to Protocol.PROTOCOL_VERSION,
            "deviceName" to identity.name,
            "deviceType" to identity.deviceType,
            "tcpPort" to tcpPort,
            "incomingCapabilities" to Protocol.CAPABILITIES,
            "outgoingCapabilities" to Protocol.CAPABILITIES,
            "application" to "Mint Connect",
            "version" to "0.1.2",
        )
        if (!target.isNullOrEmpty()) {
            body["targetDeviceId"] = target
            body["targetProtocolVersion"] = Protocol.PROTOCOL_VERSION
        }
        return body
    }

    private fun runConnection(connection: TlsConnection) {
        try {
            // Both sides send first, then read: this cannot deadlock.
            connection.sendPacket(
                Protocol.makePacket("mintconnect.identity", identityBody(connection.deviceId), nextId()),
            )
            val remote = connection.readPacket()
            if (Protocol.typeOf(remote) != "mintconnect.identity") {
                throw ProtocolException("identité chiffrée attendue")
            }
            val body = Protocol.bodyOf(remote)
            val remoteId = body["deviceId"] as? String
            val version = (body["protocolVersion"] as? Number)?.toInt()
            if (!Protocol.validDeviceId(remoteId) || remoteId == identity.deviceId ||
                version != Protocol.PROTOCOL_VERSION
            ) {
                throw ProtocolException("identité distante invalide")
            }
            val target = body["targetDeviceId"] as? String
            if (target != null && target != identity.deviceId) {
                throw ProtocolException("identité destinée à un autre appareil")
            }
            if (connection.deviceId.isNotEmpty() && remoteId != connection.deviceId) {
                throw ProtocolException("identité distante inattendue")
            }
            val id = remoteId as String
            if (connection.peerCommonName != id) {
                throw ProtocolException("CN du certificat différent de l'identité chiffrée")
            }
            val oldRecord = store.get(id)
            if (oldRecord?.paired == true &&
                !Crypto.certificatesMatch(oldRecord.fingerprint, connection.peerCertificateDer)
            ) {
                throw ProtocolException("certificat différent du pair associé")
            }
            connection.deviceId = id
            connection.peerName = Protocol.sanitizeDeviceName(body["deviceName"])
            connection.peerType = body["deviceType"] as? String ?: "phone"
            (body["tcpPort"] as? Number)?.toInt()?.takeIf { it in 1..65535 }?.let { connection.port = it }
            val capabilities = (body["incomingCapabilities"] as? List<*>)
                ?.filterIsInstance<String>() ?: emptyList()
            val paired = oldRecord?.paired == true && oldRecord.fingerprint.isNotEmpty() &&
                Crypto.certificatesMatch(oldRecord.fingerprint, connection.peerCertificateDer)
            val previous = connections.put(id, connection)
            if (previous != null && previous !== connection) previous.close()
            store.upsert(
                DeviceRecord(
                    deviceId = id,
                    name = connection.peerName,
                    deviceType = connection.peerType,
                    fingerprint = connection.peerFingerprint,
                    paired = paired,
                    capabilities = capabilities,
                    address = connection.address,
                    port = connection.port,
                    lastSeen = System.currentTimeMillis(),
                ),
            )
            reconnectAttempts.remove(id)
            reconnectTasks.remove(id)?.cancel(false)
            emit(
                "connected",
                mapOf(
                    "deviceId" to id,
                    "name" to connection.peerName,
                    "deviceType" to connection.peerType,
                    "paired" to paired,
                    "fingerprint" to connection.peerFingerprint,
                ),
            )
            executor.execute { readLoop(connection) }
        } catch (error: Exception) {
            connection.close()
            if (running) {
                emit("connection_error", mapOf("deviceId" to connection.deviceId, "error" to error.message))
            }
        }
    }

    private fun readLoop(connection: TlsConnection) {
        val id = connection.deviceId
        try {
            while (running && connections[id] === connection) {
                val packet = connection.readPacket()
                if (Protocol.typeOf(packet) == "mintconnect.file") {
                    receiveFile(connection, packet)
                    continue
                }
                val payloadSize = Protocol.payloadSizeOf(packet)
                if (payloadSize > 0) connection.stream.discardExact(payloadSize)
                handlePacket(connection, packet)
            }
        } catch (error: Exception) {
            if (running) {
                emit("connection_closed", mapOf("deviceId" to id, "error" to error.message))
            }
        } finally {
            val pairedNow = runCatching { isPairedConnection(connection) }.getOrDefault(false)
            val removed = connections.remove(id, connection)
            connection.close()
            if (removed) emit("disconnected", mapOf("deviceId" to id))
            if (running && pairedNow && settings.autoReconnect) scheduleReconnect(id)
        }
    }

    private fun pluginAllowed(connection: TlsConnection, plugin: String): Boolean =
        store.get(connection.deviceId)?.disabledPlugins?.contains(plugin) != true

    fun setDevicePermissions(deviceId: String, disabledPlugins: List<String>) {
        store.setDisabledPlugins(deviceId, disabledPlugins)
        emit("permissions_changed", mapOf("deviceId" to deviceId, "disabledPlugins" to disabledPlugins))
    }

    private fun handlePacket(connection: TlsConnection, packet: JsonObject) {
        val type = Protocol.typeOf(packet)
        val body = Protocol.bodyOf(packet)
        if (type == "mintconnect.pair") {
            handlePair(connection, body)
            return
        }
        if (!isPairedConnection(connection)) {
            emit(
                "rejected",
                mapOf("deviceId" to connection.deviceId, "packetType" to type, "reason" to "association requise"),
            )
            return
        }
        val plugin = type.split(".").getOrNull(1)
        if (plugin != null && !pluginAllowed(connection, plugin)) {
            emit(
                "rejected",
                mapOf(
                    "deviceId" to connection.deviceId,
                    "packetType" to type,
                    "reason" to "plugin $plugin désactivé pour cet appareil",
                ),
            )
            return
        }
        when (type) {
            "mintconnect.ping" -> {
                val message = body["message"]?.toString().orEmpty()
                emit("ping", mapOf("deviceId" to connection.deviceId, "message" to message))
                if (body["reply"] != true) {
                    sendOn(connection, "mintconnect.ping", mapOf("message" to message, "reply" to true))
                }
            }
            "mintconnect.clipboard" -> receiveClipboard(connection, body)
            "mintconnect.notification" -> receiveNotification(connection, body)
            "mintconnect.battery" -> emit("battery", mapOf("deviceId" to connection.deviceId, "body" to body))
            "mintconnect.media" -> emit("media", mapOf("deviceId" to connection.deviceId, "body" to body))
            "mintconnect.media.request" -> emit(
                "media_request", mapOf("deviceId" to connection.deviceId, "body" to body),
            )
            "mintconnect.remote" -> {
                if (!settings.remoteInputEnabled) {
                    emit(
                        "rejected",
                        mapOf(
                            "deviceId" to connection.deviceId,
                            "packetType" to type,
                            "reason" to "entrée distante désactivée",
                        ),
                    )
                } else {
                    // Injection into another app is intentionally not performed;
                    // the event is available to the native UI for explicit action.
                    emit("remote_received", mapOf("deviceId" to connection.deviceId, "body" to body))
                }
            }
            "mintconnect.volume" -> {
                val volume = (body["volume"] as? Number)?.toInt() ?: return
                adapter.setVolume(volume, body["muted"] as? Boolean)
                emit("volume_changed", mapOf("deviceId" to connection.deviceId, "body" to body))
            }
            "mintconnect.find_phone" -> {
                adapter.findPhone()
                emit("find_phone", mapOf("deviceId" to connection.deviceId))
            }
            "mintconnect.command" -> emit(
                "rejected",
                mapOf(
                    "deviceId" to connection.deviceId,
                    "packetType" to type,
                    "reason" to "commandes non configurées",
                ),
            )
            "mintconnect.file.result" -> emit(
                "file_result", mapOf("deviceId" to connection.deviceId, "body" to body),
            )
            "mintconnect.command.result" -> emit(
                "command_result", mapOf("deviceId" to connection.deviceId, "body" to body),
            )
            else -> emit(
                "packet_received", mapOf("deviceId" to connection.deviceId, "packetType" to type),
            )
        }
    }

    private fun receiveClipboard(connection: TlsConnection, body: JsonObject) {
        if (!settings.clipboardEnabled) return
        val content = body["content"] as? String ?: return
        if (content.length > 1024 * 1024) return
        val timestamp = (body["timestamp"] as? Number)?.toLong() ?: 0L
        synchronized(clipboardTimes) {
            val previous = clipboardTimes[connection.deviceId] ?: 0L
            if (timestamp > 0 && timestamp <= previous) return
            clipboardTimes[connection.deviceId] = timestamp
        }
        clipboardSuppressionUntil = System.currentTimeMillis() + 1500L
        adapter.setClipboard(content)
        emit("clipboard_received", mapOf("deviceId" to connection.deviceId, "content" to content))
    }

    private fun receiveNotification(connection: TlsConnection, body: JsonObject) {
        if (!settings.notificationsEnabled) return
        val id = body["id"] as? String ?: ""
        if (body["isCancel"] == true) {
            adapter.cancelNotification(id)
            emit("notification_cancel", mapOf("deviceId" to connection.deviceId, "body" to body))
            return
        }
        val title = (body["title"] as? String ?: "Notification").take(256)
        val text = (body["text"] as? String ?: body["ticker"] as? String ?: "").take(4096)
        adapter.showNotification(id, title, text)
        emit("notification_received", mapOf("deviceId" to connection.deviceId, "body" to body))
    }

    private fun handlePair(connection: TlsConnection, body: JsonObject) {
        val requested = body["pair"] as? Boolean ?: return
        val id = connection.deviceId
        if (!requested) {
            pendingPairs.remove(id)
            incomingPairs.remove(id)
            acceptedPairs.remove(id)
            confirmedPairs.remove(id)
            pendingResponses.remove(id)
            if (store.isPaired(id)) store.setUnpaired(id)
            emit("unpaired", mapOf("deviceId" to id))
            return
        }
        val timestamp = (body["timestamp"] as? Number)?.toLong()
        if (timestamp == null || kotlin.math.abs(System.currentTimeMillis() / 1000L - timestamp) > 1800L) {
            sendOn(connection, "mintconnect.pair", mapOf("pair" to false))
            return
        }
        // A response completes the requester; it must never trigger another
        // pair=true exchange.
        if (body["response"] == true) {
            if (body["confirmed"] == true) {
                val accepted = acceptedPairs[id]
                if (accepted?.timestamp == timestamp) markPaired(connection)
            } else if (pendingPairs[id] == timestamp) {
                if (id in confirmedPairs) {
                    confirmOutgoing(connection, timestamp)
                } else {
                    // Conserver la réponse jusqu'à la validation visuelle du
                    // demandeur ; ne jamais associer prématurément.
                    pendingResponses[id] = timestamp
                }
            }
            return
        }
        if (isPairedConnection(connection)) return
        try {
            connection.peerCertificateDer
        } catch (_: Exception) {
            return
        }
        incomingPairs[id] = PendingPair(timestamp, connection)
        val code = try {
            val remote = connection.socket.session.peerCertificates.filterIsInstance<X509Certificate>().first()
            Crypto.verificationCode(identity.publicKeyBytes, Crypto.publicKeyBytes(remote), timestamp)
        } catch (_: Exception) {
            "--------"
        }
        emit(
            "pair_request",
            mapOf(
                "deviceId" to id,
                "name" to connection.peerName,
                "deviceType" to connection.peerType,
                "timestamp" to timestamp,
                "verificationCode" to code,
                "fingerprint" to connection.peerFingerprint,
            ),
        )
    }

    private fun markPaired(connection: TlsConnection) {
        val id = connection.deviceId
        val fingerprint = connection.peerFingerprint
        if (fingerprint.isEmpty()) return
        store.markPaired(
            id,
            connection.peerName,
            connection.peerType,
            fingerprint,
            address = connection.address,
            port = connection.port,
        )
        pendingPairs.remove(id)
        incomingPairs.remove(id)
        acceptedPairs.remove(id)
        confirmedPairs.remove(id)
        pendingResponses.remove(id)
        emit("paired", mapOf("deviceId" to id, "name" to connection.peerName, "fingerprint" to fingerprint))
    }

    private fun acceptIncoming(connection: TlsConnection, timestamp: Long) {
        val id = connection.deviceId
        incomingPairs.remove(id)
        acceptedPairs[id] = PendingPair(timestamp, connection)
        sendOn(
            connection,
            "mintconnect.pair",
            mapOf("pair" to true, "timestamp" to timestamp, "response" to true),
        )
        emit("pair_accepted", mapOf("deviceId" to id, "timestamp" to timestamp))
    }

    private fun confirmOutgoing(connection: TlsConnection, timestamp: Long) {
        sendOn(
            connection,
            "mintconnect.pair",
            mapOf("pair" to true, "timestamp" to timestamp, "response" to true, "confirmed" to true),
        )
        markPaired(connection)
    }

    fun requestPair(deviceId: String) {
        val connection = connections[deviceId] ?: throw IllegalStateException("appareil non connecté")
        val timestamp = System.currentTimeMillis() / 1000L
        pendingPairs[deviceId] = timestamp
        confirmedPairs.remove(deviceId)
        pendingResponses.remove(deviceId)
        acceptedPairs.remove(deviceId)
        val code = try {
            val remote = connection.socket.session.peerCertificates.filterIsInstance<X509Certificate>().first()
            Crypto.verificationCode(identity.publicKeyBytes, Crypto.publicKeyBytes(remote), timestamp)
        } catch (_: Exception) {
            "--------"
        }
        onWriter {
            sendOn(connection, "mintconnect.pair", mapOf("pair" to true, "timestamp" to timestamp))
            emit(
                "pair_request_sent",
                mapOf(
                    "deviceId" to deviceId,
                    "timestamp" to timestamp,
                    "verificationCode" to code,
                    "fingerprint" to connection.peerFingerprint,
                ),
            )
        }
    }

    fun confirmPair(deviceId: String) {
        if (!pendingPairs.containsKey(deviceId)) throw IllegalStateException("aucune demande en attente")
        confirmedPairs.add(deviceId)
        val responseTimestamp = pendingResponses[deviceId]
        val connection = connections[deviceId]
        if (responseTimestamp != null && connection != null) {
            pendingResponses.remove(deviceId)
            onWriter { confirmOutgoing(connection, responseTimestamp) }
        }
        emit("pair_confirmed", mapOf("deviceId" to deviceId))
    }

    fun acceptPair(deviceId: String, timestamp: Long? = null) {
        val pending = incomingPairs[deviceId] ?: throw IllegalStateException("aucune demande en attente")
        if (timestamp != null && timestamp != pending.timestamp) {
            throw IllegalArgumentException("timestamp d'association invalide")
        }
        onWriter { acceptIncoming(pending.connection, pending.timestamp) }
    }

    fun rejectPair(deviceId: String) {
        val pending = incomingPairs.remove(deviceId)
        pendingPairs.remove(deviceId)
        acceptedPairs.remove(deviceId)
        confirmedPairs.remove(deviceId)
        pendingResponses.remove(deviceId)
        if (pending != null) {
            onWriter { sendOn(pending.connection, "mintconnect.pair", mapOf("pair" to false)) }
        }
        emit("pair_rejected", mapOf("deviceId" to deviceId))
    }

    fun cancelPairRequest(deviceId: String) {
        val connection = connections[deviceId]
        pendingPairs.remove(deviceId)
        incomingPairs.remove(deviceId)
        acceptedPairs.remove(deviceId)
        confirmedPairs.remove(deviceId)
        pendingResponses.remove(deviceId)
        if (connection != null) {
            onWriter { sendOn(connection, "mintconnect.pair", mapOf("pair" to false)) }
        }
        emit("pair_cancelled", mapOf("deviceId" to deviceId))
    }

    fun unpair(deviceId: String) {
        val connection = connections[deviceId]
        pendingPairs.remove(deviceId)
        incomingPairs.remove(deviceId)
        acceptedPairs.remove(deviceId)
        confirmedPairs.remove(deviceId)
        pendingResponses.remove(deviceId)
        store.setUnpaired(deviceId)
        if (connection != null) onWriter { sendOn(connection, "mintconnect.pair", mapOf("pair" to false)) }
        emit("unpaired", mapOf("deviceId" to deviceId))
    }

    fun ping(deviceId: String? = null) = onWriter {
        forEachPaired(deviceId) { sendOn(it, "mintconnect.ping", mapOf("message" to "ping", "reply" to false)) }
    }

    fun clipboardChanged(content: String, deviceId: String? = null) {
        if (!settings.clipboardEnabled || content.length > 1024 * 1024) return
        val body = mapOf(
            "content" to content,
            "timestamp" to System.currentTimeMillis(),
            "source" to identity.deviceId,
        )
        onWriter { forEachPaired(deviceId) { sendOn(it, "mintconnect.clipboard", body) } }
    }

    fun notification(
        title: String,
        text: String,
        deviceId: String? = null,
        notificationId: String? = null,
    ) {
        if (!settings.notificationsEnabled) return
        val safeTitle = title.take(256)
        val safeText = text.take(4096)
        val body = mapOf(
            "id" to (notificationId ?: Protocol.newDeviceId()),
            "title" to safeTitle,
            "text" to safeText,
            "ticker" to "$safeTitle: $safeText".take(4096),
            "appName" to "Mint Connect",
            "isClearable" to true,
            "silent" to false,
            "time" to System.currentTimeMillis().toString(),
        )
        onWriter { forEachPaired(deviceId) { sendOn(it, "mintconnect.notification", body) } }
    }

    fun notificationCancel(id: String, deviceId: String? = null) {
        if (!settings.notificationsEnabled || id.isEmpty()) return
        val body = mapOf("id" to id, "isCancel" to true)
        onWriter { forEachPaired(deviceId) { sendOn(it, "mintconnect.notification", body) } }
    }

    fun batteryChanged(charge: Int, charging: Boolean, deviceId: String? = null) {
        val body = mapOf(
            "currentCharge" to charge.coerceIn(-1, 100),
            "isCharging" to charging,
            "thresholdEvent" to 0,
        )
        onWriter { forEachPaired(deviceId) { sendOn(it, "mintconnect.battery", body) } }
    }

    fun command(commandId: String, deviceId: String? = null) {
        val id = commandId.trim()
        if (!settings.commandsEnabled || id.isEmpty() || id.length > 128) {
            emit("error", mapOf("deviceId" to deviceId, "error" to "commandes configurées non autorisées"))
            return
        }
        onWriter {
            forEachPaired(deviceId) {
                sendOn(it, "mintconnect.command", mapOf("commandId" to id))
            }
        }
    }

    fun mediaAction(action: String, deviceId: String? = null) {
        if (action !in setOf("Play", "Pause", "PlayPause", "Next", "Previous", "Stop")) return
        onWriter {
            forEachPaired(deviceId) {
                sendOn(it, "mintconnect.media.request", mapOf("action" to action, "player" to ""))
            }
        }
    }

    fun remoteAction(body: JsonObject, deviceId: String? = null) {
        if (!settings.remoteInputEnabled) return
        onWriter { forEachPaired(deviceId) { sendOn(it, "mintconnect.remote", body) } }
    }

    fun volumeChanged(volume: Int, muted: Boolean? = null, deviceId: String? = null) {
        val body = mapOf("volume" to volume.coerceIn(0, 100), "muted" to muted)
        onWriter { forEachPaired(deviceId) { sendOn(it, "mintconnect.volume", body) } }
    }

    fun findPhone(deviceId: String? = null) = onWriter {
        forEachPaired(deviceId) { sendOn(it, "mintconnect.find_phone", emptyMap()) }
    }

    fun sendFiles(deviceId: String, uris: List<Uri>) {
        val selected = uris.take(100)
        if (selected.isEmpty()) return
        executor.execute {
            val connection = connections[deviceId]
            if (connection == null || !isPairedConnection(connection)) {
                emit("file_error", mapOf("deviceId" to deviceId, "error" to "appareil non associé ou non connecté"))
                return@execute
            }
            try {
                // Inspect every URI before sending anything, so a bad name or
                // unreadable URI cannot leave a partially described batch.
                val files = selected.map { FileTransfers.inspect(appContext, it) }
                for ((index, file) in files.withIndex()) {
                    val transferId = Protocol.newDeviceId()
                    val body = linkedMapOf<String, Any?>(
                        "transferId" to transferId,
                        "filename" to file.name,
                        "size" to file.size,
                        "sha256" to file.sha256,
                        "index" to index,
                        "count" to files.size,
                    )
                    val packet = Protocol.makePacket("mintconnect.file", body, nextId(), file.size)
                    emit(
                        "file_sending",
                        mapOf("deviceId" to deviceId, "filename" to file.name, "size" to file.size),
                    )
                    FileTransfers.open(appContext, file).use { input ->
                        connection.sendPacket(
                            packet,
                            input,
                            progress = { sent, total ->
                                emit(
                                    "file_progress",
                                    mapOf(
                                        "deviceId" to deviceId,
                                        "filename" to file.name,
                                        "sent" to sent,
                                        "total" to total,
                                    ),
                                )
                            },
                        )
                    }
                    emit(
                        "file_sent",
                        mapOf("deviceId" to deviceId, "filename" to file.name, "size" to file.size),
                    )
                }
            } catch (error: Exception) {
                emit("file_error", mapOf("deviceId" to deviceId, "error" to error.message))
            }
        }
    }

    private fun receiveFile(connection: TlsConnection, packet: JsonObject) {
        val body = Protocol.bodyOf(packet)
        val size = Protocol.payloadSizeOf(packet)
        val transferId = (body["transferId"] as? String ?: Protocol.newDeviceId()).take(128)
        var filenameForResult = body["filename"]?.toString() ?: "fichier"
        if (!isPairedConnection(connection)) {
            connection.stream.discardExact(size)
            emit(
                "rejected",
                mapOf(
                    "deviceId" to connection.deviceId,
                    "packetType" to "mintconnect.file",
                    "reason" to "association requise",
                ),
            )
            return
        }
        if (!pluginAllowed(connection, "file")) {
            connection.stream.discardExact(size)
            emit(
                "rejected",
                mapOf(
                    "deviceId" to connection.deviceId,
                    "packetType" to "mintconnect.file",
                    "reason" to "fichiers désactivés pour cet appareil",
                ),
            )
            return
        }
        if (!settings.receiveFiles) {
            connection.stream.discardExact(size)
            sendOn(
                connection,
                "mintconnect.file.result",
                mapOf("transferId" to transferId, "success" to false, "error" to "réception désactivée"),
            )
            return
        }
        var sink: ReceiveSink? = null
        var copyStarted = false
        try {
            if (!packet.containsKey("payloadSize")) throw ProtocolException("payloadSize absent")
            val filename = Protocol.safeFilename(body["filename"])
            filenameForResult = filename
            val bodySize = integer(body["size"]) ?: throw ProtocolException("taille de fichier invalide")
            if (bodySize != size) throw ProtocolException("taille de payload incohérente")
            val expectedHash = body["sha256"] as? String
            if (expectedHash == null || !Regex("^[0-9a-fA-F]{64}$").matches(expectedHash)) {
                throw ProtocolException("empreinte de fichier invalide")
            }
            if (body["transferId"] !is String || (body["transferId"] as String).length > 128) {
                throw ProtocolException("identifiant de transfert invalide")
            }
            val index = integer(body["index"]) ?: throw ProtocolException("index invalide")
            val count = integer(body["count"]) ?: throw ProtocolException("count invalide")
            if (count !in 1..100 || index !in 0 until count) throw ProtocolException("index/count invalides")
            val activeSink = FileTransfers.createReceiveSink(appContext, filename)
            sink = activeSink
            val digest = MessageDigest.getInstance("SHA-256")
            var received = 0L
            copyStarted = true
            connection.stream.copyExact(size) { chunk ->
                activeSink.output.write(chunk)
                digest.update(chunk)
                received += chunk.size
                emit(
                    "file_progress",
                    mapOf(
                        "deviceId" to connection.deviceId,
                        "filename" to filename,
                        "sent" to received,
                        "total" to size,
                    ),
                )
            }
            val actualHash = Crypto.hex(digest.digest())
            if (!MessageDigest.isEqual(
                    actualHash.lowercase().toByteArray(Charsets.US_ASCII),
                    expectedHash.lowercase().toByteArray(Charsets.US_ASCII),
                )
            ) {
                throw ProtocolException("empreinte du fichier reçue incorrecte")
            }
            activeSink.commit()
            val savedSink = activeSink
            sink = null
            sendOn(
                connection,
                "mintconnect.file.result",
                mapOf("transferId" to transferId, "success" to true, "filename" to savedSink.displayName),
            )
            emit(
                "file_received",
                mapOf(
                    "deviceId" to connection.deviceId,
                    "filename" to savedSink.displayName,
                    "path" to savedSink.location,
                    "size" to size,
                ),
            )
        } catch (error: Exception) {
            runCatching { sink?.abort() }
            if (!copyStarted && size > 0) {
                // The payload is still untouched: drain it to retain framing.
                connection.stream.discardExact(size)
            }
            sendOn(
                connection,
                "mintconnect.file.result",
                mapOf(
                    "transferId" to transferId,
                    "success" to false,
                    "filename" to filenameForResult,
                    "error" to error.message,
                ),
            )
            emit(
                "file_error",
                mapOf("deviceId" to connection.deviceId, "filename" to filenameForResult, "error" to error.message),
            )
            if (copyStarted || error is EOFException) throw error
        }
    }

    private fun integer(value: Any?): Long? = when (value) {
        is Byte, is Short, is Int, is Long -> (value as Number).toLong()
        else -> null
    }

    private fun isPairedConnection(connection: TlsConnection): Boolean {
        val record = store.get(connection.deviceId) ?: return false
        if (!record.paired || record.fingerprint.isEmpty()) return false
        return runCatching {
            Crypto.certificatesMatch(record.fingerprint, connection.peerCertificateDer)
        }.getOrDefault(false)
    }

    private fun forEachPaired(deviceId: String?, block: (TlsConnection) -> Unit) {
        for (connection in connections.values) {
            if (deviceId != null && connection.deviceId != deviceId) continue
            if (isPairedConnection(connection)) block(connection)
        }
    }

    private fun sendOn(connection: TlsConnection, type: String, body: JsonObject) {
        try {
            connection.sendPacket(Protocol.makePacket(type, body, nextId()))
        } catch (error: Exception) {
            emit("error", mapOf("deviceId" to connection.deviceId, "error" to error.message))
        }
    }

    private fun onWriter(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) executor.execute { block() } else block()
    }

    private fun nextId(): Long = packetCounter.incrementAndGet()

    private fun emit(name: String, data: Map<String, Any?> = emptyMap()) {
        val event = ConnectEvent(name, data)
        for (listener in listeners) {
            runCatching { listener(event) }
        }
    }

    private fun scheduleReconnect(deviceId: String) {
        if (!running || reconnectTasks.containsKey(deviceId) || connecting.contains(deviceId)) return
        val record = store.get(deviceId) ?: return
        if (!record.paired || record.address.isEmpty()) return
        val attempt = reconnectAttempts[deviceId] ?: 0
        reconnectAttempts[deviceId] = attempt + 1
        val delay = minOf(300_000L, (1L shl minOf(attempt, 8)) * 1000L)
        val future = scheduler.schedule({
            reconnectTasks.remove(deviceId)
            if (!running || connections.containsKey(deviceId) || connecting.contains(deviceId)) return@schedule
            val current = store.get(deviceId)
            if (current?.paired == true && current.address.isNotEmpty()) {
                connectTo(deviceId, current.address, current.port)
                if (!connections.containsKey(deviceId) && !connecting.contains(deviceId)) scheduleReconnect(deviceId)
            } else {
                scheduleReconnect(deviceId)
            }
        }, delay, TimeUnit.MILLISECONDS)
        reconnectTasks[deviceId] = future
    }
}
