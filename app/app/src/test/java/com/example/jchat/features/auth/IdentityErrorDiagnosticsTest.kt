package com.example.jchat.features.auth

import com.example.jchat.data.auth.JChatApiException
import org.junit.Assert.assertEquals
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
            path = "/bak/api/identities/bootstrap-challenges"
        )

        val diagnostic = buildIdentityErrorDiagnostic(
            serverUrl = "http://jchat.jakdev.com",
            operation = "Crear identidad segura",
            failure = failure,
            lastCompletedStep = "recovery_key_proof_signed"
        )

        assertTrue(diagnostic.contains("operation=POST /bak/api/identities/bootstrap-challenges"))
        assertTrue(diagnostic.contains("operation_label=Crear identidad segura"))
        assertTrue(diagnostic.contains("last_completed_step=recovery_key_proof_signed"))
        assertTrue(diagnostic.contains("http_status=500"))
        assertTrue(diagnostic.contains("database failure"))
        assertFalse(diagnostic.contains("sensitive-token"))
    }

    @Test
    fun sessionErrorDiagnosticExplainsWhyLoginWasShownAndRedactsSecrets() {
        val failure = JChatApiException(
            statusCode = 401,
            responseBody = """{"message":"session revoked","access_token":"sensitive-token"}""",
            message = "Session rejected: Bearer sensitive-token",
            method = "GET",
            path = "/bak/api/identities/current"
        )

        val diagnostic = buildSessionErrorDiagnostic(
            serverUrl = "https://jchat.example.com",
            operation = "Consultar identidad para restaurar la sesión",
            reason = "server_rejected_active_session",
            failure = failure,
            nextAction = "cleared_saved_token_and_returned_to_login"
        )

        assertTrue(diagnostic.contains("operation=GET /bak/api/identities/current"))
        assertTrue(diagnostic.contains("reason=server_rejected_active_session"))
        assertTrue(diagnostic.contains("next_action=cleared_saved_token_and_returned_to_login"))
        assertTrue(diagnostic.contains("http_status=401"))
        assertTrue(diagnostic.contains("session revoked"))
        assertFalse(diagnostic.contains("sensitive-token"))
    }
}
