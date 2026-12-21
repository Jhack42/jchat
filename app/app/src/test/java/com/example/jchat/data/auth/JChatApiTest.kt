package com.example.jchat.data.auth

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import com.sun.net.httpserver.HttpServer
import java.util.concurrent.atomic.AtomicReference

class JChatApiTest {
    @Test
    fun doesNotFallbackToHttpWhenHttpsProbeFails() = runBlocking {
        val attempted = mutableListOf<String>()
        val exception = assertThrows(IllegalStateException::class.java) {
            runBlocking {
                JChatApi.findReachableServer("chat.example.com:9016") { candidate ->
                    attempted += candidate
                    throw IOException("HTTPS is unavailable")
                }
            }
        }

        assertTrue(exception.message?.contains("HTTPS") == true)
        assertEquals(
            listOf("https://chat.example.com:9016"),
            attempted
        )
    }

    @Test
    fun registrationUsesTheWebRegistrationEndpointAndPayload() = runBlocking {
        val requestPath = AtomicReference<String>()
        val requestBody = AtomicReference<String>()
        val frontendOrigin = AtomicReference<String>()
        val server = testServer(
            "/api/mobile/auth/register",
            201,
            JSONObject()
                .put("success", true)
                .put("message", "Registro exitoso")
                .put("accountStatus", "verification_pending")
                .put("notificationTitle", "Correo de verificación enviado")
                .put("emailSent", true)
                .put("emailStatus", "sent")
        ) {
            requestPath.set(it.requestURI.path)
            requestBody.set(it.requestBody.bufferedReader(Charsets.UTF_8).use { body -> body.readText() })
            frontendOrigin.set(it.requestHeaders.getFirst("X-Frontend-Origin"))
        }

        try {
            val result = JChatApi.register(
                serverUrl = serverOrigin(server),
                username = "jchat_user",
                email = "user@example.com",
                password = "password123",
                terms = true
            )

            val body = JSONObject(requestBody.get())
            assertEquals("/bak/api/mobile/auth/register", requestPath.get())
            assertEquals(serverOrigin(server), frontendOrigin.get())
            assertEquals("jchat_user", body.getString("username"))
            assertEquals("user@example.com", body.getString("email"))
            assertEquals("password123", body.getString("password"))
            assertTrue(body.getBoolean("terms"))
            assertEquals("verification_pending", result.accountStatus)
            assertEquals("Correo de verificación enviado", result.notificationTitle)
            assertEquals(true, result.emailSent)
            assertEquals("sent", result.emailStatus)
            assertEquals("Registro exitoso", result.message)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun emailVerificationPostsTheTokenToTheSelectedServer() = runBlocking {
        val requestPath = AtomicReference<String>()
        val requestBody = AtomicReference<String>()
        val requestMethod = AtomicReference<String>()
        val server = testServer(
            "/api/mobile/auth/verify-email",
            200,
            JSONObject()
                .put("success", true)
                .put("message", "Correo verificado correctamente.")
        ) {
            requestPath.set(it.requestURI.path)
            requestMethod.set(it.requestMethod)
            requestBody.set(it.requestBody.bufferedReader(Charsets.UTF_8).use { body -> body.readText() })
        }

        try {
            val message = JChatApi.verifyEmail(serverOrigin(server), "verification-token")
            assertEquals("/bak/api/mobile/auth/verify-email", requestPath.get())
            assertEquals("POST", requestMethod.get())
            assertEquals("verification-token", JSONObject(requestBody.get()).getString("token"))
            assertEquals("Correo verificado correctamente.", message)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun recoveryRegistrationUsesTheExpectedEndpointAndOnlyPublicKeyMaterial() = runBlocking {
        val requestPath = AtomicReference<String>()
        val requestBody = AtomicReference<String>()
        val authorization = AtomicReference<String>()
        val response = JSONObject()
            .put("challengeId", "00000000-0000-4000-8000-000000000001")
            .put("operation", "REGISTER_RECOVERY_KEY")
            .put("userId", "42")
            .put("sessionId", "00000000-0000-4000-8000-000000000005")
            .put("identityId", "00000000-0000-4000-8000-000000000002")
            .put("identityRef", "jchat:identity:v1:ed25519-sha256:Vkdap1RjR0wChd9dvyvKtz2mUTWIOem3dIGy6rEHcIw")
            .put("deviceId", "00000000-0000-4000-8000-000000000003")
            .put("serverId", "00000000-0000-4000-8000-000000000004")
            .put("expiresAt", 1_893_456_000)
            .put("nonce", "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE")
            .put("recoveryKeyId", "rk1:H_0l_KftxGmBw2YCorGcGhOnWThDOPACQmBaAh4_WB8")
            .put("recoveryPublicKey", "lWMzLXzq-dbss9SWVrtZYWxh3RpIAwT1RPaOuL4qbwE")
        val server = testServer("/api/identities/recovery-key/registration-challenges", 200, response) {
            requestPath.set(it.requestURI.path)
            requestBody.set(it.requestBody.bufferedReader(Charsets.UTF_8).use { body -> body.readText() })
            authorization.set(it.requestHeaders.getFirst("Authorization"))
        }

        try {
            val challenge = JChatApi.requestRecoveryKeyChallenge(
                serverUrl = serverOrigin(server),
                token = "session-token",
                recoveryPublicKey = ByteArray(32) { 7 }
            )

            val body = JSONObject(requestBody.get())
            assertEquals("/bak/api/identities/recovery-key/registration-challenges", requestPath.get())
            assertEquals("Bearer session-token", authorization.get())
            assertEquals(IdentityProtocol.encode(ByteArray(32) { 7 }), body.getString("recoveryPublicKey"))
            assertFalse(body.has("phrase"))
            assertFalse(body.has("privateKey"))
            assertEquals("REGISTER_RECOVERY_KEY", challenge.operation)
            assertEquals("00000000-0000-4000-8000-000000000002", challenge.identityId)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun recoveryConfirmationSendsTheThreeSignaturesAndNoRecoverySecret() = runBlocking {
        val requestBody = AtomicReference<String>()
        val response = JSONObject()
            .put("configured", true)
            .put("status", "ACTIVE")
            .put("keyId", "rk1:H_0l_KftxGmBw2YCorGcGhOnWThDOPACQmBaAh4_WB8")
            .put("publicKey", "lWMzLXzq-dbss9SWVrtZYWxh3RpIAwT1RPaOuL4qbwE")
            .put("protocolVersion", 1)
            .put("registeredAt", "2026-12-13T20:00:00Z")
        val server = testServer("/api/identities/recovery-key/confirm", 200, response) {
            requestBody.set(it.requestBody.bufferedReader(Charsets.UTF_8).use { body -> body.readText() })
        }

        try {
            val status = JChatApi.confirmRecoveryKey(
                serverOrigin(server),
                "session-token",
                "00000000-0000-4000-8000-000000000001",
                "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE",
                ByteArray(64) { 1 },
                ByteArray(64) { 2 },
                ByteArray(64) { 3 }
            )

            val body = JSONObject(requestBody.get())
            assertEquals("ACTIVE", status.status)
            assertEquals("00000000-0000-4000-8000-000000000001", body.getString("challengeId"))
            assertEquals(IdentityProtocol.encode(ByteArray(64) { 1 }), body.getString("identitySignature"))
            assertEquals(IdentityProtocol.encode(ByteArray(64) { 2 }), body.getString("deviceSignature"))
            assertEquals(IdentityProtocol.encode(ByteArray(64) { 3 }), body.getString("recoverySignature"))
            assertFalse(body.has("phrase"))
            assertFalse(body.has("privateKey"))
            assertFalse(body.has("seed"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun recoveryApiSurfacesTheBackendErrorMessage() = runBlocking {
        val server = testServer(
            "/api/identities/recovery-key",
            401,
            JSONObject().put("success", false).put("message", "Autenticación requerida")
        )

        try {
            val failure = assertThrows(IllegalStateException::class.java) {
                runBlocking {
                    JChatApi.recoveryKeyStatus(serverOrigin(server), "revoked-token")
                }
            }
            assertEquals("Autenticación requerida", failure.message)
            assertEquals(401, (failure as JChatApiException).statusCode)
            assertEquals("GET", failure.method)
            assertEquals("/bak/api/identities/recovery-key", failure.path)
            assertTrue(failure.responseBody.contains("Autenticación requerida"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun htmlErrorResponseHasAConciseMessageAndRetainsDiagnosticBody() = runBlocking {
        val html = "<!DOCTYPE html><html><body>Next.js not found</body></html>"
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/bak/api/identities/realtime-route/42") { exchange ->
            val payload = html.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
            exchange.sendResponseHeaders(404, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        server.start()

        try {
            val failure = assertThrows(IllegalStateException::class.java) {
                runBlocking {
                    JChatApi.realtimeRoute(serverOrigin(server), "session-token", "42")
                }
            } as JChatApiException

            assertEquals(
                "El servidor devolvió una página HTML en lugar de JSON (HTTP 404).",
                failure.message
            )
            assertEquals("text/html; charset=utf-8", failure.responseContentType)
            assertTrue(failure.responseBody.contains("Next.js not found"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun realtimeAccessTokenUsesTheBoundDeviceEndpoint() = runBlocking {
        val requestPath = AtomicReference<String>()
        val requestMethod = AtomicReference<String>()
        val contentType = AtomicReference<String>()
        val requestBody = AtomicReference<String>()
        val authorization = AtomicReference<String>()
        val server = testServer(
            "/api/identities/devices/00000000-0000-4000-8000-000000000003/realtime-token",
            200,
            JSONObject().put("accessToken", "short-lived-realtime-token")
        ) {
            requestPath.set(it.requestURI.path)
            requestMethod.set(it.requestMethod)
            contentType.set(it.requestHeaders.getFirst("Content-Type"))
            requestBody.set(it.requestBody.bufferedReader(Charsets.UTF_8).use { body -> body.readText() })
            authorization.set(it.requestHeaders.getFirst("Authorization"))
        }

        @Test
        fun realtimeRouteUsesTheAuthenticatedRecipientEndpoint() = runBlocking {
            val requestPath = AtomicReference<String>()
            val authorization = AtomicReference<String>()
            val server = testServer(
                "/api/identities/realtime-route/42",
                200,
                JSONObject()
                    .put("identityId", "00000000-0000-4000-8000-000000000001")
                    .put("identityRef", "jchat:identity:v1:ed25519-sha256:" + "A".repeat(43))
                    .put("deviceId", "00000000-0000-4000-8000-000000000002")
                    .put("deviceName", "Android")
                    .put(
                        "activeDevices",
                        org.json.JSONArray().put(
                            JSONObject()
                                .put("deviceId", "00000000-0000-4000-8000-000000000002")
                                .put("deviceName", "Android")
                                .put("signingPublicKey", "A".repeat(43))
                        )
                    )
            ) {
                requestPath.set(it.requestURI.path)
                authorization.set(it.requestHeaders.getFirst("Authorization"))
            }

            try {
                val route = JChatApi.realtimeRoute(
                    serverOrigin(server),
                    "session-token",
                    "42"
                )

                assertEquals("/bak/api/identities/realtime-route/42", requestPath.get())
                assertEquals("Bearer session-token", authorization.get())
                assertEquals("00000000-0000-4000-8000-000000000001", route.identityId)
                assertEquals("00000000-0000-4000-8000-000000000002", route.deviceId)
                assertEquals(1, route.activeDevices.size)
                assertEquals(
                    "00000000-0000-4000-8000-000000000002",
                    route.activeDevices.single().deviceId
                )
            } finally {
                server.stop(0)
            }
        }

        try {
            val accessToken = JChatApi.realtimeAccessToken(
                serverUrl = serverOrigin(server),
                token = "session-token",
                deviceId = "00000000-0000-4000-8000-000000000003"
            )

            assertEquals(
                "/bak/api/identities/devices/00000000-0000-4000-8000-000000000003/realtime-token",
                requestPath.get()
            )
            assertEquals("POST", requestMethod.get())
            assertTrue(contentType.get().startsWith("application/json"))
            assertEquals("{}", requestBody.get())
            assertEquals("Bearer session-token", authorization.get())
            assertEquals("short-lived-realtime-token", accessToken)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun currentIdentityMapsTheServerSessionAndIdentityIdentifiers() = runBlocking {
        val authorization = AtomicReference<String>()
        val server = testServer(
            "/api/identities/current",
            200,
            JSONObject()
                .put("configured", true)
                .put("userId", "42")
                .put("sessionId", "session-1")
                .put("identityId", "identity-1")
                .put("identityRef", "jchat:identity:v1:ed25519-sha256:fingerprint")
                .put("status", "ACTIVE")
                .put("sessionDeviceId", "device-1")
        ) {
            authorization.set(it.requestHeaders.getFirst("Authorization"))
        }

        @Test
        fun currentIdentityMapsJsonNullDeviceAsMissing() = runBlocking {
            val server = testServer(
                "/api/identities/current",
                200,
                JSONObject()
                    .put("configured", true)
                    .put("sessionDeviceId", JSONObject.NULL)
            )

            try {
                val identity = JChatApi.currentIdentity(serverOrigin(server), "session-token")
                assertNull(identity.sessionDeviceId)
            } finally {
                server.stop(0)
            }
        }

        try {
            val identity = JChatApi.currentIdentity(serverOrigin(server), "session-token")

            assertEquals("Bearer session-token", authorization.get())
            assertEquals("42", identity.userId)
            assertEquals("session-1", identity.sessionId)
            assertEquals("identity-1", identity.identityId)
            assertEquals("device-1", identity.sessionDeviceId)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun currentAccountRejectsAStoredTokenWhenTheServerReportsAnInactiveSession() = runBlocking {
        val authorization = AtomicReference<String>()
        val server = testServer(
            "/api/mobile/auth/check",
            200,
            JSONObject().put("authenticated", false)
        ) {
            authorization.set(it.requestHeaders.getFirst("Authorization"))
        }

        try {
            assertNull(JChatApi.currentAccount(serverOrigin(server), "stale-session-token"))
            assertEquals("Bearer stale-session-token", authorization.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun serverIdUsesTheAuthenticatedIdentityEndpoint() = runBlocking {
        val requestPath = AtomicReference<String>()
        val authorization = AtomicReference<String>()
        val server = testServer(
            "/api/identities/server",
            200,
            JSONObject().put("serverId", "server-1")
        ) {
            requestPath.set(it.requestURI.path)
            authorization.set(it.requestHeaders.getFirst("Authorization"))
        }

        @Test
        fun pushRegistrationUsesTheAuthenticatedDeviceEndpoint() = runBlocking {
            val requestPath = AtomicReference<String>()
            val requestMethod = AtomicReference<String>()
            val authorization = AtomicReference<String>()
            val requestBody = AtomicReference<String>()
            val server = testServer(
                "/api/mobile/push/register",
                204,
                JSONObject()
            ) {
                requestPath.set(it.requestURI.path)
                requestMethod.set(it.requestMethod)
                authorization.set(it.requestHeaders.getFirst("Authorization"))
                requestBody.set(it.requestBody.bufferedReader(Charsets.UTF_8).use { body ->
                    body.readText()
                })
            }

            try {
                JChatApi.registerPushToken(
                    serverOrigin(server),
                    "session-token",
                    "fcm-token"
                )
                assertEquals("/bak/api/mobile/push/register", requestPath.get())
                assertEquals("POST", requestMethod.get())
                assertEquals("Bearer session-token", authorization.get())
                assertEquals("fcm-token", JSONObject(requestBody.get()).getString("token"))
            } finally {
                server.stop(0)
            }
        }

        @Test
        fun realtimeMessagePolicyUsesTheAuthenticatedServerPolicyEndpoint() = runBlocking {
            val requestPath = AtomicReference<String>()
            val authorization = AtomicReference<String>()
            val server = testServer(
                "/api/realtime/message-policy",
                200,
                JSONObject()
                    .put("mode", "RAM")
                    .put("messageTtlSeconds", 3600)
                    .put("maxMessagesPerRecipient", 100)
                    .put("maxBytesPerRecipient", 1024)
                    .put("maxBytesGlobal", 4096)
                    .put("cleanupIntervalSeconds", 30)
            ) {
                requestPath.set(it.requestURI.path)
                authorization.set(it.requestHeaders.getFirst("Authorization"))
            }

            try {
                val policy = JChatApi.realtimeMessagePolicy(
                    serverOrigin(server),
                    "session-token"
                )
                assertEquals("/bak/api/realtime/message-policy", requestPath.get())
                assertEquals("Bearer session-token", authorization.get())
                assertEquals("RAM", policy.mode)
                assertEquals(3600L, policy.messageTtlSeconds)
                assertEquals(100, policy.maxMessagesPerRecipient)
            } finally {
                server.stop(0)
            }
        }

        try {
            assertEquals("server-1", JChatApi.serverId(serverOrigin(server), "session-token"))
            assertEquals("/bak/api/identities/server", requestPath.get())
            assertEquals("Bearer session-token", authorization.get())
        } finally {
            server.stop(0)
        }
    }

    private fun testServer(
        path: String,
        statusCode: Int,
        response: JSONObject,
        capture: (com.sun.net.httpserver.HttpExchange) -> Unit = {}
    ): HttpServer {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val requestPath = if (path.startsWith("/api/")) {
            "/bak$path"
        } else {
            path
        }
        server.createContext(requestPath) { exchange ->
            capture(exchange)
            val payload = response.toString().toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(statusCode, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        server.start()
        return server
    }

    private fun serverOrigin(server: HttpServer): String =
        "http://127.0.0.1:${server.address.port}"
}
