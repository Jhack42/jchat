package org.benchmark.identity;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.Message;
import com.google.firebase.messaging.MessagingErrorCode;
import com.google.firebase.messaging.AndroidConfig;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@ApplicationScoped
public class FirebasePushSender {
    private static final Logger LOG = Logger.getLogger(FirebasePushSender.class);
    private static final String APP_NAME = "jchat-push";
    private static final long CALL_PUSH_TTL_SAFETY_MILLIS = 5_000;

    @Inject
    PushEndpointService endpoints;

    @Inject
    PushTokenCipher cipher;

    @ConfigProperty(name = "push.firebase.credentials-path")
    Optional<String> credentialsPath;

    public void sendPending(UUID identityId, UUID deviceId, UUID messageId, String conversationId) {
        LOG.infof(
                "PUSH_EVENT_RECEIVED_BY_QUARKUS identity_id=%s device_id=%s message_id=%s",
                identityId, deviceId, messageId);
        FirebaseMessaging messaging = messaging();
        if (messaging == null) {
            LOG.warn("FCM está deshabilitado: no se enviará una notificación.");
            return;
        }
        List<PushEndpoint> activeEndpoints = endpoints.activeFor(identityId, deviceId);
        LOG.infof("FCM_SEND_STARTED endpoint_count=%d message_id=%s", activeEndpoints.size(), messageId);
        for (PushEndpoint endpoint : activeEndpoints) {
            String token;
            try {
                token = cipher.decrypt(endpoint.encryptedToken);
            } catch (IllegalStateException exception) {
                endpoints.revokeInvalid(endpoint);
                LOG.warn("Se revocó un endpoint FCM cuyo token no pudo descifrarse.");
                continue;
            }
            Message.Builder builder = Message.builder()
                    .setToken(token)
                    .setAndroidConfig(AndroidConfig.builder()
                            .setPriority(AndroidConfig.Priority.HIGH)
                            .setTtl(java.time.Duration.ofHours(24).toMillis())
                            .build())
                    .putData("kind", "message_pending")
                    .putData("message_id", messageId.toString())
                    .putData("recipient_identity_id", identityId.toString())
                    .putData("recipient_device_id", deviceId.toString());
            if (conversationId != null && !conversationId.isBlank()) {
                builder.putData("conversation_id", conversationId);
            }
            try {
                messaging.send(builder.build());
                LOG.infof("FCM_SEND_ACCEPTED message_id=%s", messageId);
            } catch (FirebaseMessagingException exception) {
                MessagingErrorCode code = exception.getMessagingErrorCode();
                if (code == MessagingErrorCode.UNREGISTERED
                        || code == MessagingErrorCode.INVALID_ARGUMENT) {
                    endpoints.revokeInvalid(endpoint);
                    LOG.warn("FCM_TOKEN_INVALID endpoint revoked");
                }
                LOG.warnf(
                        "FCM_SEND_FAILED code=%s",
                        code == null ? "unknown" : code.name());
            }
        }
    }

    public void sendIncomingCall(
            UUID recipientIdentityId,
            UUID recipientDeviceId,
            UUID callId,
            UUID senderIdentityId,
            UUID senderDeviceId,
            String callType,
            long createdAt,
            long expiresAt) {
        IncomingCallPayload payload = incomingCallPayload(
                callId,
                recipientIdentityId,
                recipientDeviceId,
                senderIdentityId,
                senderDeviceId,
                callType,
                createdAt,
                expiresAt,
                System.currentTimeMillis());
        if (payload == null) {
            return;
        }
        LOG.infof(
                "CALL_PUSH_EVENT_RECEIVED call_id=%s recipient_device_id=%s",
                callId, recipientDeviceId);
        FirebaseMessaging messaging = messaging();
        if (messaging == null) {
            LOG.warn("Firebase está deshabilitado: no se enviará una notificación de llamada.");
            return;
        }
        List<PushEndpoint> activeEndpoints = endpoints.activeFor(
                recipientIdentityId, recipientDeviceId);
        for (PushEndpoint endpoint : activeEndpoints) {
            String token;
            try {
                token = cipher.decrypt(endpoint.encryptedToken);
            } catch (IllegalStateException exception) {
                endpoints.revokeInvalid(endpoint);
                LOG.warn("Se revocó un endpoint FCM cuyo token no pudo descifrarse.");
                continue;
            }
            try {
                messaging.send(incomingCallMessage(
                        token,
                        payload));
                LOG.infof("CALL_PUSH_SEND_ACCEPTED call_id=%s", callId);
            } catch (FirebaseMessagingException exception) {
                MessagingErrorCode code = exception.getMessagingErrorCode();
                if (code == MessagingErrorCode.UNREGISTERED
                        || code == MessagingErrorCode.INVALID_ARGUMENT) {
                    endpoints.revokeInvalid(endpoint);
                    LOG.warn("FCM_TOKEN_INVALID endpoint revoked");
                }
                LOG.warnf(
                        "CALL_PUSH_SEND_FAILED code=%s",
                        code == null ? "unknown" : code.name());
            }
        }
    }

    static IncomingCallPayload incomingCallPayload(
            UUID callId,
            UUID recipientIdentityId,
            UUID recipientDeviceId,
            UUID senderIdentityId,
            UUID senderDeviceId,
            String callType,
            long createdAt,
            long expiresAt,
            long nowMillis) {
        long ttlMillis = expiresAt - nowMillis - CALL_PUSH_TTL_SAFETY_MILLIS;
        if (!"VOICE".equals(callType)
                || ttlMillis <= 0
                || ttlMillis > 300_000
                || createdAt < nowMillis - 300_000
                || createdAt > nowMillis + 5_000
                || expiresAt <= createdAt
                || expiresAt - createdAt > 300_000) {
            return null;
        }
        return new IncomingCallPayload(
                AndroidConfig.Priority.HIGH,
                ttlMillis,
                Map.of(
                        "kind", "call_invite",
                        "call_id", callId.toString(),
                        "recipient_identity_id", recipientIdentityId.toString(),
                        "recipient_device_id", recipientDeviceId.toString(),
                        "sender_identity_id", senderIdentityId.toString(),
                        "sender_device_id", senderDeviceId.toString(),
                        "call_type", "VOICE",
                        "created_at", Long.toString(createdAt),
                        "expires_at", Long.toString(expiresAt)));
    }

    static Message incomingCallMessage(String token, IncomingCallPayload payload) {
        return Message.builder()
                .setToken(token)
                .setAndroidConfig(AndroidConfig.builder()
                        .setPriority(payload.priority())
                        .setTtl(payload.ttlMillis())
                        .build())
                .putAllData(payload.data())
                .build();
    }

    record IncomingCallPayload(
            AndroidConfig.Priority priority,
            long ttlMillis,
            Map<String, String> data) {
    }

    private FirebaseMessaging messaging() {
        String configured = credentialsPath
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .orElse(null);
        if (configured == null) {
            return null;
        }
        try {
            FirebaseApp app = FirebaseApp.getApps().stream()
                    .filter(candidate -> APP_NAME.equals(candidate.getName()))
                    .findFirst()
                    .orElseGet(() -> {
                        try {
                            Path path = Path.of(configured);
                            if (!Files.isRegularFile(path)) {
                                throw new IllegalStateException(
                                        "El archivo de credenciales Firebase no existe.");
                            }
                            GoogleCredentials credentials = GoogleCredentials.fromStream(
                                    Files.newInputStream(path));
                            FirebaseOptions options = FirebaseOptions.builder()
                                    .setCredentials(credentials)
                                    .build();
                            return FirebaseApp.initializeApp(options, APP_NAME);
                        } catch (IOException exception) {
                            throw new IllegalStateException(
                                    "No se pudieron cargar las credenciales Firebase.", exception);
                        }
                    });
            return FirebaseMessaging.getInstance(app);
        } catch (IllegalStateException exception) {
            LOG.warn("Firebase Admin no está disponible; se omite el envío.");
            return null;
        }
    }
}
