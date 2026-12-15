package com.example.jchat.features.auth

import com.example.jchat.data.auth.JChatApiException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.example.jchat.features.auth.normalizeRecoveryConfirmation

class IdentityErrorDiagnosticsTest {
    @Test
    fun confirmationWordLookupHandlesMalformedAndClearedPhraseMaterial() {
        val words = "first second third".toCharArray()

        assertEquals("second", recoveryPhraseWord(words, 1))
        assertNull(recoveryPhraseWord(words, -1))
        assertNull(recoveryPhraseWord(words, 3))

        words.fill('\u0000')
        assertNull(recoveryPhraseWord(words, 1))
    }

    @Test
    fun normalizesOptionalRecoveryWordNumbers() {
        assertEquals("palabra", normalizeRecoveryConfirmation(" 5. palabra "))
        assertEquals("palabra", normalizeRecoveryConfirmation("5: palabra"))
        assertEquals("palabra", normalizeRecoveryConfirmation("palabra"))
    }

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
            failure = failure,
            lastCompletedStep = "recovery_key_proof_signed"
        )

        assertTrue(diagnostic.contains("operation=POST /api/identities/bootstrap-challenges"))
        assertTrue(diagnostic.contains("operation_label=Crear identidad segura"))
        assertTrue(diagnostic.contains("last_completed_step=recovery_key_proof_signed"))
        assertTrue(diagnostic.contains("http_status=500"))
        assertTrue(diagnostic.contains("database failure"))
        assertFalse(diagnostic.contains("sensitive-token"))
    }
}
