package com.example.jchat.features.auth

import com.example.jchat.data.auth.JChatApiException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IdentityErrorDiagnosticsTest {
    @Test
    fun copiedIdentityErrorIncludesHttpDetailsAndRedactsSecrets() {
        val failure = JChatApiException(
            statusCode = 500,
            responseBody = """{"success":false,"message":"database failure","access_token":"sensitive-token"}""",
            message = "Error del servidor (500).",
            method = "POST",
            path = "/api/identities/bootstrap-challenges"
        )

        val diagnostic = buildIdentityErrorDiagnostic(
            serverUrl = "http://192.168.1.51:8080",
            operation = "Crear identidad segura",
            failure = failure
        )

        assertTrue(diagnostic.contains("operation=POST /api/identities/bootstrap-challenges"))
        assertTrue(diagnostic.contains("http_status=500"))
        assertTrue(diagnostic.contains("database failure"))
        assertFalse(diagnostic.contains("sensitive-token"))
    }
}
