package com.example.jchat.data.realtime

import org.junit.Assert.assertEquals
import org.junit.Test

class HistoryTransferProtocolTest {
    @Test
    fun requestSigningBytesMatchRealtimeCanonicalContract() {
        val bytes = HistoryTransferProtocol.requestSigningBytes(
            transferId = "transfer",
            senderIdentityId = "identity",
            senderDeviceId = "web-device",
            recipientIdentityId = "identity",
            recipientDeviceId = "android-device"
        )

        assertEquals(
            "JCHAT_HISTORY_TRANSFER_REQUEST_V1\n" +
                "transfer_id=transfer\n" +
                "sender_identity_id=identity\n" +
                "sender_device_id=web-device\n" +
                "recipient_identity_id=identity\n" +
                "recipient_device_id=android-device",
            bytes.toString(Charsets.UTF_8)
        )
    }

    @Test
    fun hashesAndEncodesBlocksDeterministically() {
        val payload = "snapshot block".toByteArray(Charsets.UTF_8)

        assertEquals(
            "6681810e32c3c551da7e596a5bc7d91f9ff3fdc4c607f7805d351093ccfa281a",
            HistoryTransferProtocol.sha256(payload)
        )
        assertEquals(
            "c25hcHNob3QgYmxvY2s",
            HistoryTransferProtocol.encode(payload)
        )
    }
}
