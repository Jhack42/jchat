package com.example.jchat.data.auth

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class JChatApiTest {
    @Test
    fun fallsBackToHttpWhenHttpsProbeFails() = runBlocking {
        val attempted = mutableListOf<String>()
        val resolved = JChatApi.findReachableServer("chat.example.com:9016") { candidate ->
            attempted += candidate
            if (candidate.startsWith("https://")) {
                throw IOException("HTTPS is unavailable")
            }
            true
        }

        assertEquals("http://chat.example.com:9016", resolved)
        assertEquals(
            listOf("https://chat.example.com:9016", "http://chat.example.com:9016"),
            attempted
        )
    }
}
