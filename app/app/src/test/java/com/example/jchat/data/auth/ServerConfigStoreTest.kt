package com.example.jchat.data.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ServerConfigStoreTest {
    @Test
    fun detectsProtocolAutomaticallyAndPrefersAnExplicitProtocol() {
        assertEquals(
            listOf("https://192.168.1.50:9016", "http://192.168.1.50:9016"),
            ServerConfigStore.serverCandidates("192.168.1.50:9016")
        )
        assertEquals(
            listOf("http://chat.example.com:9016", "https://chat.example.com:9016"),
            ServerConfigStore.serverCandidates("http://chat.example.com:9016/")
        )
        assertEquals(
            "https://chat.example.com:9443",
            ServerConfigStore.normalizeServerUrl("https://chat.example.com:9443/")
        )
        assertEquals(
            listOf("https://chat.example.com", "http://chat.example.com"),
            ServerConfigStore.serverCandidates("https://chat.example.com")
        )
    }

    @Test
    fun rejectsUnsupportedOrUnsafeAddressComponents() {
        assertThrows(IllegalArgumentException::class.java) {
            ServerConfigStore.normalizeServerUrl("ftp://chat.example.com")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ServerConfigStore.normalizeServerUrl("user:password@chat.example.com")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ServerConfigStore.normalizeServerUrl("chat.example.com/api")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ServerConfigStore.normalizeServerUrl("chat.example.com:70000")
        }
    }
}
