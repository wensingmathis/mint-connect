package com.mintconnect.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class StoreTest {
    @Test
    fun discoveryDoesNotErasePairing() {
        val directory = Files.createTempDirectory("mint-store-test").toFile()
        val store = DeviceStore(directory.resolve("devices.json"))
        val id = "a".repeat(32)
        store.markPaired(id, "Téléphone", "phone", "b".repeat(64))
        store.setDisabledPlugins(id, listOf("file"))
        store.upsert(DeviceRecord(id, "Nouveau nom", "phone", "", false))
        val saved = store.get(id)!!
        assertTrue(saved.paired)
        assertEquals("b".repeat(64), saved.fingerprint)
        assertEquals(listOf("file"), saved.disabledPlugins)
        assertEquals(listOf("file"), DeviceStore(directory.resolve("devices.json")).get(id)!!.disabledPlugins)
        assertTrue(directory.resolve("devices.json").exists())
        store.setUnpaired(id)
        assertFalse(store.isPaired(id))
    }

    @Test
    fun settingsRoundTrip() {
        val directory = Files.createTempDirectory("mint-settings-test").toFile()
        val path = directory.resolve("settings.json")
        val settings = SettingsStore(path)
        settings.clipboardEnabled = false
        settings.remoteInputEnabled = true
        val loaded = SettingsStore(path)
        assertFalse(loaded.clipboardEnabled)
        assertTrue(loaded.remoteInputEnabled)
        assertFalse(loaded.commandsEnabled)
    }
}
