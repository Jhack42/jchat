package com.example.jchat.core.navigation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileTransferAcceptStateTest {
    @Test
    fun acceptsRecipientResponseWhileOfferIsPendingOrOffered() {
        assertTrue(isAcceptableFileTransferAcceptState("PENDING"))
        assertTrue(isAcceptableFileTransferAcceptState("OFFERED"))
        assertTrue(isAcceptableFileTransferAcceptState("SENDING"))
        assertTrue(isAcceptableFileTransferAcceptState("WAITING_COMPLETION"))
    }

    @Test
    fun ignoresRecipientResponseAfterTransferIsTerminal() {
        assertFalse(isAcceptableFileTransferAcceptState("COMPLETE"))
        assertFalse(isAcceptableFileTransferAcceptState("CANCELLED"))
        assertFalse(isAcceptableFileTransferAcceptState("ERROR"))
    }
}
