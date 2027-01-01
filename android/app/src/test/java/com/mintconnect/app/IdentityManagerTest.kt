package com.mintconnect.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.security.Provider
import java.security.Security

class IdentityManagerTest {
    @Test
    fun createsAndReloadsIdentityWithoutSystemBcProvider() {
        val original = Security.getProvider("BC")
        val directory = Files.createTempDirectory("mint-identity-test").toFile()
        try {
            // Simule le provider limité présent sur certaines versions d'Android.
            // La génération doit utiliser le provider Bouncy Castle embarqué.
            Security.removeProvider("BC")
            Security.addProvider(object : Provider("BC", 1.0, "test double") {})
            val first = IdentityManager(directory).loadOrCreate()
            assertTrue(first.deviceId.isNotBlank())
            val second = IdentityManager(directory).loadOrCreate()
            assertEquals(first.deviceId, second.deviceId)
            assertEquals(first.fingerprint, second.fingerprint)
        } finally {
            Security.removeProvider("BC")
            original?.let { Security.addProvider(it) }
            directory.deleteRecursively()
        }
    }
}
