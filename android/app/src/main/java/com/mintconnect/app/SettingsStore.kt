package com.mintconnect.app

import com.mintconnect.app.protocol.Json
import java.io.File

/** Local options only; no values leave the device except explicit packets. */
class SettingsStore(private val path: File) {
    private val lock = Any()
    private val values = mutableMapOf<String, Any?>()

    init {
        values.putAll(defaults)
        load()
    }

    private fun load() {
        if (!path.exists()) return
        try {
            val loaded = Json.parse(path.readText(Charsets.UTF_8)) as? Map<*, *> ?: return
            for (key in defaults.keys) {
                val value = loaded[key]
                val default = defaults[key]
                if (value != null && default is Boolean && value is Boolean) values[key] = value
                if (value != null && default is Number && value is Number) values[key] = value.toInt()
            }
        } catch (_: Exception) {
            // Keep safe defaults if a preference file is damaged.
        }
    }

    fun getBoolean(key: String): Boolean = synchronized(lock) {
        values[key] as? Boolean ?: defaults[key] as? Boolean ?: false
    }

    fun setBoolean(key: String, value: Boolean) {
        require(defaults[key] is Boolean) { "option booléenne inconnue: $key" }
        synchronized(lock) {
            values[key] = value
            saveLocked()
        }
    }

    fun getInt(key: String): Int = synchronized(lock) {
        (values[key] as? Number)?.toInt() ?: (defaults[key] as? Number)?.toInt() ?: 0
    }

    fun setInt(key: String, value: Int) {
        require(defaults[key] is Number) { "option numérique inconnue: $key" }
        synchronized(lock) {
            values[key] = value
            saveLocked()
        }
    }

    var clipboardEnabled: Boolean
        get() = getBoolean("clipboardEnabled")
        set(value) = setBoolean("clipboardEnabled", value)

    var notificationsEnabled: Boolean
        get() = getBoolean("notificationsEnabled")
        set(value) = setBoolean("notificationsEnabled", value)

    /** Remote input is opt-in in both directions. */
    var remoteInputEnabled: Boolean
        get() = getBoolean("remoteInputEnabled")
        set(value) = setBoolean("remoteInputEnabled", value)

    var receiveFiles: Boolean
        get() = getBoolean("receiveFiles")
        set(value) = setBoolean("receiveFiles", value)

    var discoveryEnabled: Boolean
        get() = getBoolean("discoveryEnabled")
        set(value) = setBoolean("discoveryEnabled", value)

    var autoReconnect: Boolean
        get() = getBoolean("autoReconnect")
        set(value) = setBoolean("autoReconnect", value)

    var commandsEnabled: Boolean
        get() = getBoolean("commandsEnabled")
        set(value) = setBoolean("commandsEnabled", value)

    var udpPort: Int
        get() = getInt("udpPort")
        set(value) = setInt("udpPort", value)

    var tcpPort: Int
        get() = getInt("tcpPort")
        set(value) = setInt("tcpPort", value)

    private fun saveLocked() = writeJsonAtomic(path, values)

    companion object {
        private val defaults = linkedMapOf<String, Any?>(
            "clipboardEnabled" to true,
            "notificationsEnabled" to true,
            "remoteInputEnabled" to false,
            "receiveFiles" to true,
            "discoveryEnabled" to true,
            "autoReconnect" to true,
            "commandsEnabled" to false,
            "udpPort" to ProtocolPorts.UDP,
            "tcpPort" to ProtocolPorts.TCP,
        )
    }
}

/** Avoids pulling Android dependencies into the small settings store. */
private object ProtocolPorts {
    const val UDP = 1716
    const val TCP = 1716
}
