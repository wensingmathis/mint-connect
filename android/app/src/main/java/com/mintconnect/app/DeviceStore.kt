package com.mintconnect.app

import com.mintconnect.app.protocol.Json
import com.mintconnect.app.protocol.JsonObject
import com.mintconnect.app.protocol.Protocol
import java.io.File

data class DeviceRecord(
    val deviceId: String,
    val name: String = "Appareil",
    val deviceType: String = "phone",
    val fingerprint: String = "",
    val paired: Boolean = false,
    val capabilities: List<String> = emptyList(),
    val address: String = "",
    val port: Int = Protocol.TCP_PORT,
    val lastSeen: Long = 0L,
    val disabledPlugins: List<String> = emptyList(),
) {
    fun toMap(): JsonObject = linkedMapOf(
        "deviceId" to deviceId,
        "name" to name,
        "deviceType" to deviceType,
        "fingerprint" to fingerprint,
        "paired" to paired,
        "capabilities" to capabilities,
        "address" to address,
        "port" to port,
        "lastSeen" to lastSeen,
        "disabledPlugins" to disabledPlugins,
    )

    companion object {
        fun fromMap(value: Map<*, *>): DeviceRecord {
            val id = value["deviceId"] ?: value["device_id"]
            if (!Protocol.validDeviceId(id)) throw IllegalArgumentException("identifiant d'appareil invalide")
            val name = Protocol.sanitizeDeviceName(value["name"] ?: value["deviceName"])
            val type = (value["deviceType"] ?: value["device_type"]) as? String ?: "phone"
            val fingerprint = (value["fingerprint"] as? String ?: "").lowercase()
            val paired = value["paired"] as? Boolean ?: false
            val capabilities = (value["capabilities"] as? List<*>)
                ?.filterIsInstance<String>() ?: emptyList()
            val address = value["address"] as? String ?: ""
            val port = (value["port"] as? Number)?.toInt()?.takeIf { it in 1..65535 } ?: Protocol.TCP_PORT
            val lastSeenValue = value["lastSeen"] ?: value["last_seen"]
            val lastSeen = (lastSeenValue as? Number)?.toLong() ?: 0L
            val disabledPlugins = ((value["disabledPlugins"] ?: value["disabled_plugins"]) as? List<*>)
                ?.filterIsInstance<String>() ?: emptyList()
            return DeviceRecord(id as String, name, type, fingerprint, paired, capabilities, address, port,
                lastSeen, disabledPlugins)
        }
    }
}

/** Thread-safe private registry. Discovery can never erase a pairing or its pin. */
class DeviceStore(private val path: File) {
    private val lock = Any()
    private val devices = LinkedHashMap<String, DeviceRecord>()

    init {
        load()
    }

    private fun load() {
        if (!path.exists()) return
        try {
            val root = Json.parse(path.readText(Charsets.UTF_8)) as? Map<*, *>
                ?: throw IllegalArgumentException("registre JSON invalide")
            val values = root["devices"] as? Map<*, *> ?: root
            for ((_, value) in values) {
                if (value is Map<*, *>) {
                    val record = DeviceRecord.fromMap(value)
                    devices[record.deviceId] = record
                }
            }
        } catch (error: Exception) {
            throw IllegalStateException("registre illisible: ${path.path}", error)
        }
    }

    fun get(deviceId: String): DeviceRecord? = synchronized(lock) { devices[deviceId] }

    fun all(): List<DeviceRecord> = synchronized(lock) {
        devices.values.sortedWith(compareBy<DeviceRecord> { !it.paired }.thenBy { it.name.lowercase() })
    }

    fun upsert(record: DeviceRecord): DeviceRecord = synchronized(lock) {
        val previous = devices[record.deviceId]
        val withPermissions = if (previous != null) {
            record.copy(disabledPlugins = previous.disabledPlugins)
        } else record
        val saved = if (previous?.paired == true) {
            withPermissions.copy(paired = true, fingerprint = previous.fingerprint)
        } else withPermissions
        devices[saved.deviceId] = saved
        saveLocked()
        saved
    }

    fun markPaired(
        deviceId: String,
        name: String,
        deviceType: String,
        fingerprint: String,
        capabilities: List<String>? = null,
        address: String = "",
        port: Int = Protocol.TCP_PORT,
    ): DeviceRecord = synchronized(lock) {
        val old = devices[deviceId]
        val record = DeviceRecord(
            deviceId = deviceId,
            name = Protocol.sanitizeDeviceName(name),
            deviceType = deviceType,
            fingerprint = fingerprint.lowercase(),
            paired = true,
            capabilities = capabilities ?: old?.capabilities ?: emptyList(),
            address = address.ifEmpty { old?.address ?: "" },
            port = if (port in 1..65535) port else old?.port ?: Protocol.TCP_PORT,
            lastSeen = old?.lastSeen ?: 0L,
            disabledPlugins = old?.disabledPlugins ?: emptyList(),
        )
        devices[deviceId] = record
        saveLocked()
        record
    }

    fun setDisabledPlugins(deviceId: String, plugins: List<String>) = synchronized(lock) {
        val allowed = setOf("clipboard", "notification", "file", "media", "remote", "volume",
            "command", "battery", "ping")
        require(plugins.all { it in allowed }) { "plugin d'autorisation invalide" }
        val record = devices[deviceId] ?: throw NoSuchElementException(deviceId)
        devices[deviceId] = record.copy(disabledPlugins = plugins.distinct().sorted())
        saveLocked()
    }

    fun setUnpaired(deviceId: String) = synchronized(lock) {
        devices[deviceId]?.let { devices[deviceId] = it.copy(paired = false, fingerprint = "") }
        saveLocked()
    }

    fun remove(deviceId: String) = synchronized(lock) {
        devices.remove(deviceId)
        saveLocked()
    }

    fun isPaired(deviceId: String): Boolean = synchronized(lock) {
        devices[deviceId]?.let { it.paired && it.fingerprint.isNotEmpty() } == true
    }

    private fun saveLocked() {
        val values = LinkedHashMap<String, Any?>()
        for ((id, record) in devices) values[id] = record.toMap()
        writeJsonAtomic(path, mapOf("devices" to values))
    }
}

internal fun writeJsonAtomic(path: File, value: Any?) {
    val parent = path.parentFile ?: throw IllegalArgumentException("chemin sans dossier parent")
    if (!parent.exists() && !parent.mkdirs()) throw IllegalStateException("impossible de créer ${parent.path}")
    parent.setReadable(false, false)
    parent.setWritable(false, false)
    parent.setReadable(true, true)
    parent.setWritable(true, true)
    parent.setExecutable(true, true)
    val temporary = File.createTempFile(".mint-connect-", ".tmp", parent)
    val backup = File(parent, ".${path.name}.bak")
    var originalMoved = false
    try {
        temporary.writeText(Json.stringify(value), Charsets.UTF_8)
        temporary.setReadable(false, false)
        temporary.setWritable(false, false)
        temporary.setExecutable(false, false)
        temporary.setReadable(true, true)
        temporary.setWritable(true, true)
        if (backup.exists() && !backup.delete()) {
            throw IllegalStateException("impossible de préparer la sauvegarde de ${path.name}")
        }
        if (path.exists()) {
            if (!path.renameTo(backup)) {
                throw IllegalStateException("impossible de sauvegarder ${path.name}")
            }
            originalMoved = true
        }
        try {
            if (!temporary.renameTo(path)) {
                temporary.copyTo(path, overwrite = true)
            }
        } catch (error: Exception) {
            if (originalMoved && backup.exists()) {
                if (path.exists()) path.delete()
                backup.renameTo(path)
            }
            throw error
        }
        if (backup.exists()) backup.delete()
    } finally {
        if (temporary.exists()) temporary.delete()
    }
}
