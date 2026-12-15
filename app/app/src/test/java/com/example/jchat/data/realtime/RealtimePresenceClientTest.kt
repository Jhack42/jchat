package com.example.jchat.data.realtime

import org.junit.Assert.assertEquals
import org.junit.Test

class RealtimePresenceClientTest {
    private val client = RealtimePresenceClient()

    @Test
    fun buildsWebSocketUrlThroughNginxForHttpOrigin() {
        assertEquals(
            "ws://192.168.1.51:8080/ws",
            client.webSocketUrl("http://192.168.1.51:8080")
        )
    }

    @Test
    fun buildsSecureWebSocketUrlForHttpsOrigin() {
        assertEquals(
            "wss://chat.example.com/ws",
            client.webSocketUrl("https://chat.example.com")
        )
    }
}
