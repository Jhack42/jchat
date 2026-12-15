package com.example.jchat.features.auth

import com.example.jchat.data.realtime.RealtimeConnectionState
import com.example.jchat.data.realtime.RealtimePresenceStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerDiagnosticsTest {
    @Test
    fun copiedReportContainsLiveFailureAndIdentifiersWithoutBearerTokens() {
        val report = buildConnectionDiagnosticText(
            currentUrl = "https://chat.example.com",
            connectionState = ServerConnectionState.CONNECTED,
            connectionMessage = "https://chat.example.com",
            realtimeStatus = RealtimePresenceStatus(
                state = RealtimeConnectionState.UNAVAILABLE,
                message = "Handshake HTTP 502",
                diagnostic = "http_status=502\nresponse_body=upstream failed\nAuthorization: Bearer sensitive-test-token\nrefresh_token=sensitive-form-token"
            ),
            identifiers = ServerIdentifiers(
                serverId = "server-42",
                userId = "user-7",
                sessionId = "session-9",
                identityConfigured = true,
                identityId = "identity-11",
                identityRef = "identity-ref-13",
                deviceId = "device-15",
                identityKeyId = "identity-key-17"
            ),
            identifiersLoading = false,
            identifiersError = null
        )

        assertTrue(report.contains("http_status=502"))
        assertTrue(report.contains("upstream failed"))
        assertTrue(report.contains("server_id=server-42"))
        assertTrue(report.contains("identity_key_id=identity-key-17"))
        assertTrue(report.contains("device_ref=not_implemented"))
        assertFalse(report.contains("sensitive-test-token"))
        assertFalse(report.contains("sensitive-form-token"))
    }

    @Test
    fun copiedReportMarksMissingIdentityIdentifiers() {
        val report = buildConnectionDiagnosticText(
            currentUrl = "https://chat.example.com",
            connectionState = ServerConnectionState.CONNECTED,
            connectionMessage = null,
            realtimeStatus = RealtimePresenceStatus.IDLE,
            identifiers = ServerIdentifiers(
                serverId = "server-42",
                userId = "user-7",
                sessionId = "session-9",
                identityConfigured = false,
                identityId = null,
                identityRef = null,
                deviceId = null,
                identityKeyId = null
            ),
            identifiersLoading = false,
            identifiersError = null
        )

        assertTrue(report.contains("identity_configured=false"))
        assertTrue(report.contains("identity_id_present=false"))
        assertTrue(report.contains("identity_ref_present=false"))
        assertTrue(report.contains("device_id_present=false"))
    }
}
