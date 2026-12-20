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
    fun confirmationValidationRejectsClearedPhraseMaterial() {
        val words = "one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen twenty twenty-one twenty-two twenty-three twenty-four".toCharArray()
        words.fill('\u0000')

        assertEquals(
            listOf(11, 22, 23),
            recoveryConfirmationMismatchPositions(
                words,
                listOf(10, 21, 22),
                listOf("eleven", "twenty-two", "twenty-three")
            )
        )
    }

    @Test
    fun normalizesOptionalRecoveryWordNumbers() {
        assertEquals("palabra", normalizeRecoveryConfirmation(" 5. palabra "))
        assertEquals("palabra", normalizeRecoveryConfirmation("5: palabra"))
        assertEquals("palabra", normalizeRecoveryConfirmation("palabra"))
    }

    @Test
    fun confirmationValidationMatchesTheRequestedPhrasePositions() {
        val words = "uno dos tres cuatro cinco seis siete ocho nueve diez once doce trece catorce quince dieciseis diecisiete dieciocho diecinueve veinte veintiuno veintidos veintitres veinticuatro".toCharArray()

        assertTrue(
            recoveryConfirmationMismatchPositions(
                words,
                listOf(3, 11, 14),
                listOf("cuatro", "12. doce", "quince")
            ).isEmpty()
        )
        assertEquals(
            listOf(4, 15),
            recoveryConfirmationMismatchPositions(
                words,
                listOf(3, 11, 14),
                listOf("incorrecta", "doce", "")
            )
        )
    }

    @Test
    fun confirmationDiagnosticExplainsMismatchWithoutRevealingPhraseWords() {
        val diagnostic = buildRecoveryConfirmationDiagnostic(
            positions = listOf(3, 11, 14),
            confirmations = listOf("incorrecta", "doce", ""),
            mismatchedPositions = listOf(4, 15)
        )

        assertTrue(diagnostic.contains("reason=confirmation_words_mismatch"))
        assertTrue(diagnostic.contains("requested_positions=4,12,15"))
        assertTrue(diagnostic.contains("mismatched_positions=4,15"))
        assertTrue(diagnostic.contains("empty_fields=1"))
        assertFalse(diagnostic.contains("incorrecta"))
    }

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
