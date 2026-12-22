use crate::{
    auth::{Principal, TokenValidator},
    call_registry::{CallOutcome, CallRegistry, ExpiredCall},
    config::{MessagePersistenceMode, Settings},
    connection::{
        ConnectionInfo, ConnectionManager, Deduplicator, DeliveryTracker, PresenceNotifier,
        now_millis,
    },
    delivery_store::{MessageDeliveryStore, NoPersistenceStore, PendingMessage, RamMessageStore},
    file_transfer::{
        BINARY_HEADER_BYTES, BinaryChunk, FileTransferMetadata, FileTransferRegistry,
        TransferError, is_lower_sha256, raw_sha256_hex, sha256_hex,
    },
    history_transfer::{
        HistoryTransferRegistry, MAX_HISTORY_BLOCK_BYTES, ack_signing_bytes, block_signing_bytes,
        cancel_signing_bytes, complete_signing_bytes, is_lower_sha256 as is_lower_history_sha256,
        request_signing_bytes, resume_signing_bytes, start_signing_bytes,
    },
    profile::{MAX_AVATAR_BYTES, PendingProfileSync, ProfileMetadataRegistry},
    protocol::{
        CALL_MAX_PAYLOAD_BYTES, CALL_PROTOCOL_VERSION, CallClientEnvelope, CallKind,
        CallServerEnvelope, ClientEvent, ServerEvent,
    },
};
use axum::{
    Router,
    extract::{
        Json, Path, State,
        ws::{Message, WebSocket, WebSocketUpgrade},
    },
    http::{HeaderMap, StatusCode, header},
    response::{IntoResponse, Response},
    routing::{get, post},
};
use base64::{Engine, engine::general_purpose::URL_SAFE_NO_PAD};
use dashmap::DashMap;
use futures_util::{SinkExt, StreamExt};
use reqwest::Client;
use serde::{Deserialize, Serialize};
use std::{sync::Arc, time::Duration};
use subtle::ConstantTimeEq;
use tokio::{net::TcpListener, sync::mpsc, time::Instant};
use tower_http::trace::TraceLayer;
use uuid::Uuid;

const MAX_PROFILE_AVATAR_FRAME_BYTES: usize = 768 * 1024;
const MAX_BINARY_FRAME_BYTES: usize = BINARY_HEADER_BYTES + 256 * 1024;
const BINARY_OUTBOUND_QUEUE_CAPACITY: usize = 4;
const MAX_CONTACT_NAME_ENTRIES: usize = 1_000;
const MAX_LOCAL_CONTACT_NAME_CHARS: usize = 120;

#[derive(Serialize)]
struct RealtimeAuthorizationRequest {
    identity_id: Uuid,
    device_id: Uuid,
    session_id: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    device_signing_public_key: Option<String>,
}

#[derive(Deserialize)]
struct RealtimeAuthorizationResponse {
    authorized: bool,
    #[serde(default)]
    reason: Option<String>,
}

#[derive(Deserialize)]
struct CallTargetResponse {
    #[serde(default, rename = "deviceIds")]
    device_ids: Vec<Uuid>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct IncomingCallPushRequest {
    call_id: Uuid,
    recipient_identity_id: Uuid,
    recipient_device_id: Uuid,
    sender_identity_id: Uuid,
    sender_device_id: Uuid,
    call_type: &'static str,
    created_at: u64,
    expires_at: u64,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum AuthorizationOutcome {
    Authorized,
    Revoked,
    Missing,
    Forbidden,
    Temporary,
}
const MESSAGE_DELETE_WINDOW_MILLIS: u64 = 60 * 60 * 60 * 1_000;

#[derive(Clone)]
struct AppState {
    settings: Arc<Settings>,
    validator: TokenValidator,
    connections: Arc<ConnectionManager>,
    calls: Arc<CallRegistry>,
    deduplicator: Arc<Deduplicator>,
    deliveries: Arc<DeliveryTracker>,
    presence: Arc<PresenceNotifier>,
    profile_metadata: Arc<ProfileMetadataRegistry>,
    delivery_store: Arc<dyn MessageDeliveryStore>,
    file_transfers: Arc<FileTransferRegistry>,
    history_transfers: Arc<HistoryTransferRegistry>,
    instance_id: Uuid,
    notification_client: Client,
    revoked_devices: Arc<DashMap<(Uuid, Uuid), u64>>,
}

pub async fn serve(listener: TcpListener, settings: Settings) -> Result<(), std::io::Error> {
    let validator = TokenValidator::new(
        &settings.jwt_public_key,
        settings.jwt_issuer.clone(),
        settings.jwt_audience.clone(),
        settings.jwt_key_id.clone(),
    )
    .map_err(|_| std::io::Error::other("invalid RS256 public key configuration"))?;
    let delivery_store: Arc<dyn MessageDeliveryStore> = match settings.message_persistence_mode {
        MessagePersistenceMode::None => Arc::new(NoPersistenceStore),
        MessagePersistenceMode::Ram => Arc::new(RamMessageStore::from_settings(&settings)),
    };
    let calls = Arc::new(CallRegistry::new(
        settings.call_invitation_ttl_seconds,
        settings.call_active_lease_seconds,
        settings.call_recovery_grace_seconds,
    ));
    let state = AppState {
        settings: Arc::new(settings),
        validator,
        connections: Arc::new(ConnectionManager::default()),
        calls,
        deduplicator: Arc::new(Deduplicator::default()),
        deliveries: Arc::new(DeliveryTracker::default()),
        presence: Arc::new(PresenceNotifier::default()),
        profile_metadata: Arc::new(ProfileMetadataRegistry::default()),
        delivery_store,
        file_transfers: Arc::new(FileTransferRegistry::default()),
        history_transfers: Arc::new(HistoryTransferRegistry::default()),
        instance_id: Uuid::new_v4(),
        notification_client: Client::new(),
        revoked_devices: Arc::new(DashMap::new()),
    };
    let cleanup_state = state.clone();
    tokio::spawn(async move {
        let mut interval = tokio::time::interval(Duration::from_secs(
            cleanup_state.settings.ram_cleanup_interval_seconds,
        ));
        loop {
            interval.tick().await;
            let expired = cleanup_state
                .delivery_store
                .expire(tokio::time::Instant::now().into_std());
            if expired > 0 {
                tracing::info!(event = "MESSAGE_EXPIRED", expired_messages = expired);
            }
        }
    });
    let history_cleanup_state = state.clone();
    tokio::spawn(async move {
        let mut interval = tokio::time::interval(Duration::from_secs(60));
        loop {
            interval.tick().await;
            let expired = history_cleanup_state
                .history_transfers
                .expire(Instant::now().into_std());
            if expired > 0 {
                tracing::info!(
                    event = "HISTORY_TRANSFER_METADATA_EXPIRED",
                    expired_transfers = expired
                );
            }
        }
    });
    let call_cleanup_state = state.clone();
    tokio::spawn(async move {
        let mut interval = tokio::time::interval(Duration::from_secs(
            call_cleanup_state.settings.call_cleanup_interval_seconds,
        ));
        loop {
            interval.tick().await;
            let now = now_millis();
            let expired_calls = call_cleanup_state.calls.expire(now);
            for call in &expired_calls {
                notify_expired_call(&call_cleanup_state, call, now);
            }
            if !expired_calls.is_empty() {
                tracing::info!(event = "CALL_EXPIRED", expired_calls = expired_calls.len());
            }
        }
    });
    let app = Router::new()
        .route("/health/live", get(|| async { "ok" }))
        .route("/health/ready", get(|| async { "ready" }))
        .route("/admin/v1/status", get(admin_status))
        .route("/admin/v1/connections", get(admin_connections))
        .route(
            "/admin/v1/connections/{connection_id}",
            get(admin_connection),
        )
        .route(
            "/admin/v1/devices/{identity_id}/{device_id}/disconnect",
            post(admin_disconnect_device),
        )
        .route("/ws", get(websocket))
        .with_state(state)
        .layer(TraceLayer::new_for_http());
    axum::serve(listener, app).await
}

async fn websocket(
    State(state): State<AppState>,
    headers: HeaderMap,
    upgrade: WebSocketUpgrade,
) -> Response {
    let Some(token) = bearer_token(&headers) else {
        return StatusCode::UNAUTHORIZED.into_response();
    };
    let principal = match state.validator.validate(&token) {
        Ok(principal) => principal,
        Err(_) => return StatusCode::UNAUTHORIZED.into_response(),
    };
    match authorize_realtime_principal(&state, &principal).await {
        AuthorizationOutcome::Authorized => {}
        AuthorizationOutcome::Revoked
        | AuthorizationOutcome::Missing
        | AuthorizationOutcome::Forbidden => {
            return StatusCode::UNAUTHORIZED.into_response();
        }
        AuthorizationOutcome::Temporary => {
            return StatusCode::SERVICE_UNAVAILABLE.into_response();
        }
    }
    if state
        .revoked_devices
        .contains_key(&(principal.identity_id, principal.device_id))
    {
        return StatusCode::UNAUTHORIZED.into_response();
    }
    if state
        .connections
        .connections_for_device(principal.identity_id, principal.device_id)
        >= state.settings.max_connections_per_device
    {
        return StatusCode::TOO_MANY_REQUESTS.into_response();
    }
    let connection_id = Uuid::new_v4();
    let state_on_upgrade = state.clone();
    let max_frame_size = state
        .settings
        .max_message_bytes
        .max(MAX_PROFILE_AVATAR_FRAME_BYTES)
        .max(MAX_BINARY_FRAME_BYTES);
    upgrade
        .max_message_size(max_frame_size)
        .protocols(["jchat.v1"])
        .on_upgrade(move |socket| handle_socket(socket, state_on_upgrade, principal, connection_id))
        .into_response()
}

fn bearer_token(headers: &HeaderMap) -> Option<String> {
    if let Some(value) = headers
        .get(header::AUTHORIZATION)
        .and_then(|value| value.to_str().ok())
    {
        if let Some((scheme, token)) = value.split_once(' ') {
            if scheme.eq_ignore_ascii_case("bearer") && !token.trim().is_empty() {
                return Some(token.trim().to_owned());
            }
        }
    }
    headers
        .get("sec-websocket-protocol")
        .and_then(|value| value.to_str().ok())
        .and_then(|protocols| {
            protocols
                .split(',')
                .map(str::trim)
                .find_map(|protocol| protocol.strip_prefix("jchat.auth."))
        })
        .filter(|token| !token.is_empty())
        .map(str::to_owned)
}

async fn authorize_realtime_principal(
    state: &AppState,
    principal: &Principal,
) -> AuthorizationOutcome {
    let Some(admin_token) = state.settings.authorization_token.as_deref() else {
        tracing::warn!(event = "REALTIME_AUTHORIZATION_UNAVAILABLE");
        return AuthorizationOutcome::Temporary;
    };
    let url = format!(
        "{}/api/identities/realtime/authorization",
        state.settings.authorization_base_url.trim_end_matches('/'),
    );
    let request = RealtimeAuthorizationRequest {
        identity_id: principal.identity_id,
        device_id: principal.device_id,
        session_id: principal.session_id.clone(),
        device_signing_public_key: principal
            .device_signing_public_key
            .as_deref()
            .map(|key| URL_SAFE_NO_PAD.encode(key)),
    };
    let response = state
        .notification_client
        .post(url)
        .bearer_auth(admin_token)
        .json(&request)
        .timeout(Duration::from_secs(3))
        .send()
        .await;
    match response {
        Ok(response) => {
            let status = response.status();
            let status_code = status.as_u16();
            let body = response.json::<RealtimeAuthorizationResponse>().await.ok();
            classify_authorization_response(status_code, body.as_ref())
        }
        Err(error) => {
            if error.is_timeout() {
                tracing::warn!(event = "REALTIME_AUTHORIZATION_TIMEOUT");
            } else {
                tracing::warn!(event = "REALTIME_AUTHORIZATION_NETWORK_ERROR");
            }
            AuthorizationOutcome::Temporary
        }
    }
}

fn classify_authorization_response(
    status_code: u16,
    body: Option<&RealtimeAuthorizationResponse>,
) -> AuthorizationOutcome {
    if status_code >= 500 || status_code == 408 || status_code == 429 {
        return AuthorizationOutcome::Temporary;
    }
    if status_code == 401 || status_code == 403 {
        let reason = body.and_then(|value| value.reason.as_deref()).unwrap_or("");
        return match reason {
            "device_revoked" | "session_revoked" | "identity_revoked" => {
                AuthorizationOutcome::Revoked
            }
            "administrative_authentication_failed" => AuthorizationOutcome::Forbidden,
            "device_not_found" | "identity_not_found" | "session_not_found" => {
                AuthorizationOutcome::Missing
            }
            _ => AuthorizationOutcome::Forbidden,
        };
    }
    if status_code == 404 {
        return AuthorizationOutcome::Missing;
    }
    if status_code >= 400 {
        return AuthorizationOutcome::Forbidden;
    }
    if status_code == 200 {
        let Some(body) = body else {
            return AuthorizationOutcome::Temporary;
        };
        if body.authorized {
            return AuthorizationOutcome::Authorized;
        }
        let reason = body.reason.as_deref().unwrap_or("");
        return match reason {
            "device_revoked" | "session_revoked" | "identity_revoked" => {
                AuthorizationOutcome::Revoked
            }
            "device_not_found" | "identity_not_found" | "session_not_found" => {
                AuthorizationOutcome::Missing
            }
            _ => AuthorizationOutcome::Forbidden,
        };
    }
    AuthorizationOutcome::Temporary
}

async fn handle_socket(
    socket: WebSocket,
    state: AppState,
    principal: Principal,
    connection_id: Uuid,
) {
    let (mut sink, mut stream) = socket.split();
    let (outbound, mut incoming) = mpsc::channel::<String>(state.settings.outbound_queue_capacity);
    let (binary_outbound, mut binary_incoming) =
        mpsc::channel::<Vec<u8>>(BINARY_OUTBOUND_QUEUE_CAPACITY);
    let connected_at = now_millis();
    let info = ConnectionInfo {
        connection_id,
        user_id: principal.user_id.clone(),
        username: principal.username.clone(),
        identity_id: principal.identity_id,
        identity_ref: principal.identity_ref.clone(),
        device_id: principal.device_id,
        device_name: principal.device_name.clone(),
        session_id: principal.session_id.clone(),
        jti: principal.jti.clone(),
        platform: principal.platform.clone(),
        connected_at,
        last_activity_at: connected_at,
        state: "CONNECTED",
    };
    if !state.connections.register_with_binary(
        info,
        outbound.clone(),
        binary_outbound,
        state.settings.max_connections_per_device,
    ) {
        let _ = sink.send(Message::Close(None)).await;
        return;
    }
    state
        .calls
        .participant_reconnected(principal.identity_id, principal.device_id, now_millis());
    state.presence.notify_online(
        principal.identity_id,
        principal.device_id,
        &ServerEvent::RecipientOnline {
            recipient_identity_id: principal.identity_id,
            recipient_device_id: principal.device_id,
        }
        .json(),
    );
    for pending in state
        .delivery_store
        .pending_for(principal.identity_id, principal.device_id)
    {
        let delivery = pending_delivery_event(&pending);
        if state.deliveries.record(
            pending.sender_identity_id,
            pending.sender_device_id,
            pending.recipient_identity_id,
            pending.recipient_device_id,
            pending.message_id,
        ) {
            let _ = outbound.try_send(delivery);
        }
    }
    let connected = ServerEvent::Connected {
        connection_id,
        identity_id: principal.identity_id,
        device_id: principal.device_id,
    };
    let _ = outbound.try_send(connected.json());
    for invitation in state.calls.pending_invitations_for(
        principal.identity_id,
        principal.device_id,
        now_millis(),
    ) {
        let envelope = CallClientEnvelope {
            protocol_version: CALL_PROTOCOL_VERSION,
            call_id: invitation.call_id,
            event_id: invitation.event_id,
            recipient_identity_id: invitation.recipient_identity_id,
            recipient_device_id: Some(invitation.recipient_device_id),
            kind: invitation.kind,
            created_at: invitation.created_at,
            expires_at: invitation.expires_at,
        };
        let event = ServerEvent::CallInvite {
            envelope: call_server_envelope_from_ids(
                invitation.sender_identity_id,
                invitation.sender_device_id,
                &envelope,
                Some(invitation.recipient_device_id),
            ),
            payload: None,
        }
        .json();
        if outbound.try_send(event).is_err() {
            tracing::warn!(
                event = "CALL_INVITATION_REPLAY_BACKPRESSURE",
                call_id = %invitation.call_id,
                recipient_device_id = %invitation.recipient_device_id
            );
        }
    }

    let mut heartbeat =
        tokio::time::interval(Duration::from_secs(state.settings.heartbeat_seconds));
    heartbeat.tick().await;
    let mut last_pong = Instant::now();
    loop {
        tokio::select! {
            maybe_message = stream.next() => {
                let Some(Ok(message)) = maybe_message else { break };
                state.connections.touch(
                    principal.identity_id,
                    principal.device_id,
                    connection_id,
                );
                match message {
                    Message::Text(text) => {
                        if text.len() > MAX_PROFILE_AVATAR_FRAME_BYTES.max(state.settings.max_message_bytes) {
                            send_error(&outbound, "frame_too_large", "El paquete supera el tamaño permitido");
                            break;
                        }

                        if handle_client_event(&state, &principal, text.as_str(), &outbound).is_err() {
                            send_error(&outbound, "invalid_event", "Evento de protocolo inválido");
                        }
                    }
                    Message::Ping(payload) => {
                        if sink.send(Message::Pong(payload)).await.is_err() { break; }
                    }
                    Message::Pong(_) => {
                        last_pong = Instant::now();
                    }
                    Message::Close(_) => break,
                    Message::Binary(frame) => {
                        handle_binary_frame(&state, &principal, frame.as_ref(), &outbound);
                    }
                }
            }
            maybe_outbound = incoming.recv() => {
                let Some(text) = maybe_outbound else { break };
                if sink.send(Message::Text(text.into())).await.is_err() { break; }
            }
            maybe_binary = binary_incoming.recv() => {
                let Some(frame) = maybe_binary else { break };
                if sink.send(Message::Binary(frame.into())).await.is_err() { break; }
            }
            _ = heartbeat.tick() => {
                if last_pong.elapsed() > Duration::from_secs(state.settings.heartbeat_timeout_seconds) {
                    break;
                }
                match authorize_realtime_principal(&state, &principal).await {
                    AuthorizationOutcome::Authorized => {}
                    AuthorizationOutcome::Revoked => {
                        let event = ServerEvent::DeviceRevoked {
                            identity_id: principal.identity_id,
                            device_id: principal.device_id,
                        }
                        .json();
                        let _ = outbound.try_send(event);
                        break;
                    }
                    AuthorizationOutcome::Temporary
                    | AuthorizationOutcome::Missing
                    | AuthorizationOutcome::Forbidden => {
                        break;
                    }
                }
                if sink.send(Message::Ping(Vec::new().into())).await.is_err() { break; }
            }
        }
    }

    let device_disconnected =
        state
            .connections
            .unregister(principal.identity_id, principal.device_id, connection_id);
    if device_disconnected {
        let affected_calls = state
            .calls
            .participant_disconnected(principal.identity_id, principal.device_id)
            .len();
        if affected_calls > 0 {
            tracing::info!(event = "CALL_PARTICIPANT_DISCONNECTED", affected_calls);
        }
    }
    let _ = sink.close().await;
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct AdminStatus {
    status: &'static str,
    instance_id: Uuid,
    active_connections: usize,
    observed_at: u64,
    persistence_mode: &'static str,
    pending_messages: usize,
    pending_bytes: usize,
    queues: usize,
    expired_messages: usize,
    capacity_rejections: usize,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ConnectionSummary {
    active_connections: usize,
    unique_users: usize,
    connected_devices: usize,
    active_sessions: usize,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct AdminConnections {
    instance_id: Uuid,
    observed_at: u64,
    summary: ConnectionSummary,
    connections: Vec<ConnectionInfo>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct AdminConnection {
    instance_id: Uuid,
    connection: ConnectionInfo,
}

#[derive(Serialize)]
struct AdminError {
    error: &'static str,
}

async fn admin_status(State(state): State<AppState>, headers: HeaderMap) -> Response {
    if let Some(response) = authorize_admin(&state, &headers) {
        return response;
    }
    let connections = state.connections.snapshot();
    let metrics = state.delivery_store.metrics();
    Json(AdminStatus {
        status: "ready",
        instance_id: state.instance_id,
        active_connections: connections.len(),
        observed_at: now_millis(),
        persistence_mode: persistence_mode_name(state.settings.message_persistence_mode),
        pending_messages: metrics.pending_messages,
        pending_bytes: metrics.pending_bytes,
        queues: metrics.queues,
        expired_messages: metrics.expired_messages,
        capacity_rejections: metrics.capacity_rejections,
    })
    .into_response()
}

async fn admin_connections(State(state): State<AppState>, headers: HeaderMap) -> Response {
    if let Some(response) = authorize_admin(&state, &headers) {
        return response;
    }
    let connections = state.connections.snapshot();
    let unique_users = connections
        .iter()
        .filter_map(|connection| connection.user_id.as_ref())
        .collect::<std::collections::HashSet<_>>()
        .len();
    let connected_devices = connections
        .iter()
        .map(|connection| connection.device_id)
        .collect::<std::collections::HashSet<_>>()
        .len();
    let active_sessions = connections
        .iter()
        .filter_map(|connection| connection.session_id.as_ref())
        .collect::<std::collections::HashSet<_>>()
        .len();
    Json(AdminConnections {
        instance_id: state.instance_id,
        observed_at: now_millis(),
        summary: ConnectionSummary {
            active_connections: connections.len(),
            unique_users,
            connected_devices,
            active_sessions,
        },
        connections,
    })
    .into_response()
}

async fn admin_connection(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path(connection_id): Path<Uuid>,
) -> Response {
    if let Some(response) = authorize_admin(&state, &headers) {
        return response;
    }
    match state.connections.connection(connection_id) {
        Some(connection) => Json(AdminConnection {
            instance_id: state.instance_id,
            connection,
        })
        .into_response(),
        None => StatusCode::NOT_FOUND.into_response(),
    }
}

async fn admin_disconnect_device(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path((identity_id, device_id)): Path<(Uuid, Uuid)>,
) -> Response {
    if let Some(response) = authorize_admin(&state, &headers) {
        return response;
    }
    state
        .revoked_devices
        .insert((identity_id, device_id), now_millis());
    let event = ServerEvent::DeviceRevoked {
        identity_id,
        device_id,
    }
    .json();
    tracing::info!(
        event = "FRONTEND_DEVICE_REVOCATION_REQUESTED",
        %identity_id,
        %device_id,
        "Realtime gateway received a frontend device revocation"
    );
    let disconnected = state
        .connections
        .disconnect_device(identity_id, device_id, &event);
    tracing::info!(
        event = "FRONTEND_DEVICE_REVOCATION_SENT",
        %identity_id,
        %device_id,
        disconnected,
        "Realtime gateway delivered the frontend revocation event"
    );
    (
        StatusCode::OK,
        Json(serde_json::json!({ "disconnected": disconnected })),
    )
        .into_response()
}

fn authorize_admin(state: &AppState, headers: &HeaderMap) -> Option<Response> {
    let Some(secret) = state.settings.admin_token.as_deref() else {
        return Some(admin_error(
            StatusCode::SERVICE_UNAVAILABLE,
            "admin_token_not_configured",
        ));
    };
    if !has_valid_admin_bearer(headers, secret) {
        return Some(admin_error(StatusCode::UNAUTHORIZED, "invalid_admin_token"));
    }
    None
}

fn admin_error(status: StatusCode, error: &'static str) -> Response {
    (status, Json(AdminError { error })).into_response()
}

fn has_valid_admin_bearer(headers: &HeaderMap, secret: &str) -> bool {
    let provided = headers
        .get(header::AUTHORIZATION)
        .and_then(|value| value.to_str().ok())
        .and_then(|value| value.split_once(' '))
        .filter(|(scheme, token)| scheme.eq_ignore_ascii_case("bearer") && !token.trim().is_empty())
        .map(|(_, token)| token.trim());
    provided.is_some_and(|provided| {
        secret.len() == provided.len() && bool::from(secret.as_bytes().ct_eq(provided.as_bytes()))
    })
}

fn call_server_envelope(
    principal: &Principal,
    envelope: &CallClientEnvelope,
    recipient_device_id: Option<Uuid>,
) -> CallServerEnvelope {
    call_server_envelope_from_ids(
        principal.identity_id,
        principal.device_id,
        envelope,
        recipient_device_id,
    )
}

fn call_server_envelope_from_ids(
    sender_identity_id: Uuid,
    sender_device_id: Uuid,
    envelope: &CallClientEnvelope,
    recipient_device_id: Option<Uuid>,
) -> CallServerEnvelope {
    CallServerEnvelope {
        protocol_version: envelope.protocol_version,
        call_id: envelope.call_id,
        event_id: envelope.event_id,
        sender_identity_id,
        sender_device_id,
        recipient_identity_id: envelope.recipient_identity_id,
        recipient_device_id,
        kind: envelope.kind,
        created_at: envelope.created_at,
        expires_at: envelope.expires_at,
    }
}

fn notify_expired_call(state: &AppState, call: &ExpiredCall, now: u64) {
    let expiration = now.saturating_add(30_000);
    if let Some(accepted_device_id) = call.accepted_device_id {
        deliver_call_timeout(
            state,
            call.call_id,
            call.kind,
            call.recipient_identity_id,
            accepted_device_id,
            call.sender_identity_id,
            call.sender_device_id,
            now,
            expiration,
        );
        deliver_call_timeout(
            state,
            call.call_id,
            call.kind,
            call.sender_identity_id,
            call.sender_device_id,
            call.recipient_identity_id,
            accepted_device_id,
            now,
            expiration,
        );
        return;
    }

    if let Some(first_invited_device) = call.invited_devices.first().copied() {
        deliver_call_timeout(
            state,
            call.call_id,
            call.kind,
            call.recipient_identity_id,
            first_invited_device,
            call.sender_identity_id,
            call.sender_device_id,
            now,
            expiration,
        );
    }
    for recipient_device_id in &call.invited_devices {
        deliver_call_timeout(
            state,
            call.call_id,
            call.kind,
            call.sender_identity_id,
            call.sender_device_id,
            call.recipient_identity_id,
            *recipient_device_id,
            now,
            expiration,
        );
    }
}

#[allow(clippy::too_many_arguments)]
fn deliver_call_timeout(
    state: &AppState,
    call_id: Uuid,
    kind: crate::protocol::CallKind,
    sender_identity_id: Uuid,
    sender_device_id: Uuid,
    recipient_identity_id: Uuid,
    recipient_device_id: Uuid,
    created_at: u64,
    expires_at: u64,
) {
    let event = ServerEvent::CallTimeout {
        envelope: CallServerEnvelope {
            protocol_version: CALL_PROTOCOL_VERSION,
            call_id,
            event_id: Uuid::new_v4(),
            sender_identity_id,
            sender_device_id,
            recipient_identity_id,
            recipient_device_id: Some(recipient_device_id),
            kind,
            created_at,
            expires_at,
        },
        payload: None,
    }
    .json();
    state
        .connections
        .deliver(recipient_identity_id, recipient_device_id, &event);
}

fn send_call_error(outbound: &mpsc::Sender<String>, code: &'static str, message: &'static str) {
    send_error(outbound, code, message);
}

fn call_error_code(error: crate::call_registry::CallError) -> (&'static str, &'static str) {
    match error {
        crate::call_registry::CallError::CallNotFound => {
            ("call_not_found", "La llamada no existe o ya finalizó")
        }
        crate::call_registry::CallError::InvalidParticipant => (
            "call_invalid_participant",
            "El participante no pertenece a la llamada",
        ),
        crate::call_registry::CallError::InvalidState => (
            "call_invalid_state",
            "El evento no es válido en el estado actual",
        ),
        crate::call_registry::CallError::CallAlreadyAccepted => (
            "call_already_accepted",
            "La llamada ya fue aceptada por otro dispositivo",
        ),
        crate::call_registry::CallError::DuplicateEvent => {
            ("call_duplicate_event", "El evento ya fue procesado")
        }
        crate::call_registry::CallError::CapacityExceeded => (
            "call_capacity_exceeded",
            "Se alcanzó el límite temporal de llamadas",
        ),
        crate::call_registry::CallError::RateLimited => (
            "call_rate_limited",
            "Espere antes de enviar otro evento de mantenimiento",
        ),
    }
}

async fn dispatch_call_invite(
    state: AppState,
    sender_identity_id: Uuid,
    sender_device_id: Uuid,
    envelope: CallClientEnvelope,
    payload: Option<serde_json::Value>,
    outbound: mpsc::Sender<String>,
) {
    if envelope.expires_at <= now_millis() {
        send_call_error(
            &outbound,
            "call_protocol_invalid",
            "La invitación expiró antes de ser procesada",
        );
        return;
    }
    let connected_devices = if let Some(device_id) = envelope.recipient_device_id {
        if state
            .connections
            .connections_for_device(envelope.recipient_identity_id, device_id)
            > 0
        {
            vec![device_id]
        } else {
            Vec::new()
        }
    } else {
        state
            .connections
            .device_ids_for_identity(envelope.recipient_identity_id)
    };

    let push_targets = if envelope.kind == CallKind::Voice {
        fetch_call_push_targets(&state, &envelope).await
    } else {
        Vec::new()
    };
    if envelope.expires_at <= now_millis() {
        send_call_error(
            &outbound,
            "call_protocol_invalid",
            "La invitación expiró antes de ser procesada",
        );
        return;
    }
    let mut recipient_devices = connected_devices.clone();
    for device_id in &push_targets {
        if !recipient_devices.contains(device_id) {
            recipient_devices.push(*device_id);
        }
    }
    if recipient_devices.is_empty() {
        send_call_error(
            &outbound,
            "call_recipient_offline",
            "El destinatario no tiene dispositivos conectados",
        );
        return;
    }

    match state.calls.invite(
        &envelope,
        sender_identity_id,
        sender_device_id,
        recipient_devices,
    ) {
        Ok(CallOutcome::Invited {
            recipient_devices,
            created_at,
            expires_at,
        }) => {
            let mut routed_envelope = envelope.clone();
            routed_envelope.created_at = created_at;
            routed_envelope.expires_at = expires_at;
            for recipient_device_id in &recipient_devices {
                if state.connections.connections_for_device(
                    routed_envelope.recipient_identity_id,
                    *recipient_device_id,
                ) == 0
                {
                    continue;
                }
                let event = ServerEvent::CallInvite {
                    envelope: call_server_envelope_from_ids(
                        sender_identity_id,
                        sender_device_id,
                        &routed_envelope,
                        Some(*recipient_device_id),
                    ),
                    payload: payload.clone(),
                }
                .json();
                state.connections.deliver(
                    routed_envelope.recipient_identity_id,
                    *recipient_device_id,
                    &event,
                );
            }
            if envelope.kind == CallKind::Voice {
                for recipient_device_id in push_targets {
                    if state
                        .connections
                        .connections_for_device(envelope.recipient_identity_id, recipient_device_id)
                        == 0
                    {
                        notify_incoming_call(
                            state.clone(),
                            &routed_envelope,
                            sender_identity_id,
                            sender_device_id,
                            recipient_device_id,
                        );
                    }
                }
            }
        }
        Ok(_) => send_call_error(
            &outbound,
            "call_invalid_state",
            "No se pudo crear la invitación",
        ),
        Err(error) => {
            let (code, message) = call_error_code(error);
            send_call_error(&outbound, code, message);
        }
    }
}

async fn fetch_call_push_targets(state: &AppState, envelope: &CallClientEnvelope) -> Vec<Uuid> {
    let Some(token) = state.settings.admin_token.clone() else {
        return Vec::new();
    };
    let url = format!(
        "{}/api/internal/realtime/call-targets",
        state.settings.notification_base_url.trim_end_matches('/')
    );
    let response = state
        .notification_client
        .post(url)
        .timeout(Duration::from_secs(3))
        .bearer_auth(token)
        .json(&serde_json::json!({
            "identityId": envelope.recipient_identity_id,
            "deviceId": envelope.recipient_device_id
        }))
        .send()
        .await;
    let response = match response {
        Ok(response) if response.status().is_success() => response,
        Ok(response) => {
            tracing::warn!(
                event = "CALL_PUSH_TARGETS_REJECTED",
                status = response.status().as_u16()
            );
            return Vec::new();
        }
        Err(error) => {
            tracing::warn!(
                event = "CALL_PUSH_TARGETS_UNAVAILABLE",
                error = %error
            );
            return Vec::new();
        }
    };
    match response.json::<CallTargetResponse>().await {
        Ok(targets) => targets
            .device_ids
            .into_iter()
            .filter(|device_id| {
                !device_id.is_nil()
                    && envelope
                        .recipient_device_id
                        .is_none_or(|requested| requested == *device_id)
            })
            .take(64)
            .collect(),
        Err(error) => {
            tracing::warn!(
                event = "CALL_PUSH_TARGETS_INVALID",
                error = %error
            );
            Vec::new()
        }
    }
}

fn notify_incoming_call(
    state: AppState,
    envelope: &CallClientEnvelope,
    sender_identity_id: Uuid,
    sender_device_id: Uuid,
    recipient_device_id: Uuid,
) {
    let Some(token) = state.settings.admin_token.clone() else {
        return;
    };
    let url = format!(
        "{}/api/internal/realtime/call-pending",
        state.settings.notification_base_url.trim_end_matches('/')
    );
    let call_id = envelope.call_id;
    let recipient_identity_id = envelope.recipient_identity_id;
    let created_at = envelope.created_at;
    let expires_at = envelope.expires_at;
    let request = IncomingCallPushRequest {
        call_id,
        recipient_identity_id,
        recipient_device_id,
        sender_identity_id,
        sender_device_id,
        call_type: "VOICE",
        created_at,
        expires_at,
    };
    tokio::spawn(async move {
        let response = state
            .notification_client
            .post(url)
            .timeout(Duration::from_secs(3))
            .bearer_auth(token)
            .json(&request)
            .send()
            .await;
        match response {
            Ok(response) if response.status().is_success() => {
                tracing::info!(
                    event = "CALL_PUSH_DISPATCHED",
                    call_id = %call_id,
                    recipient_identity_id = %recipient_identity_id
                );
            }
            Ok(response) => {
                tracing::warn!(
                    event = "CALL_PUSH_REJECTED",
                    call_id = %call_id,
                    status = response.status().as_u16()
                );
            }
            Err(error) => {
                tracing::warn!(
                    event = "CALL_PUSH_UNAVAILABLE",
                    call_id = %call_id,
                    error = %error
                );
            }
        }
    });
}

fn handle_call_event(
    state: &AppState,
    principal: &Principal,
    event_name: &'static str,
    envelope: CallClientEnvelope,
    payload: Option<serde_json::Value>,
    outbound: &mpsc::Sender<String>,
) {
    let now = now_millis();
    if envelope.protocol_version != CALL_PROTOCOL_VERSION
        || envelope.call_id.is_nil()
        || envelope.event_id.is_nil()
        || envelope.recipient_identity_id.is_nil()
        || envelope.created_at > now.saturating_add(5 * 60 * 1000)
        || envelope.expires_at <= envelope.created_at
        || envelope.expires_at.saturating_sub(envelope.created_at) > 5 * 60 * 1000
        || (event_name == "call_invite" && envelope.expires_at <= now)
    {
        send_call_error(
            outbound,
            "call_protocol_invalid",
            "El evento de llamada no contiene datos válidos",
        );
        return;
    }
    if !principal.can_send {
        send_call_error(
            outbound,
            "call_permission_denied",
            "El token no permite señalización de llamadas",
        );
        return;
    }
    if let Some(value) = payload.as_ref() {
        if serde_json::to_vec(value)
            .map(|bytes| bytes.len())
            .unwrap_or(CALL_MAX_PAYLOAD_BYTES + 1)
            > CALL_MAX_PAYLOAD_BYTES
        {
            send_call_error(
                outbound,
                "call_protocol_invalid",
                "El payload de señalización supera el límite permitido",
            );
            return;
        }
    }

    match event_name {
        "call_invite" => {
            let state = state.clone();
            let envelope = envelope.clone();
            let payload = payload.clone();
            let outbound = outbound.clone();
            let sender_identity_id = principal.identity_id;
            let sender_device_id = principal.device_id;
            tokio::spawn(async move {
                dispatch_call_invite(
                    state,
                    sender_identity_id,
                    sender_device_id,
                    envelope,
                    payload,
                    outbound,
                )
                .await;
            });
        }
        "call_ringing" => {
            match state
                .calls
                .ringing(&envelope, principal.identity_id, principal.device_id)
            {
                Ok(CallOutcome::Ringing {
                    sender_identity_id,
                    sender_device_id,
                }) => {
                    let mut outgoing = envelope.clone();
                    outgoing.recipient_identity_id = sender_identity_id;
                    outgoing.recipient_device_id = Some(sender_device_id);
                    let event = ServerEvent::CallRinging {
                        envelope: call_server_envelope(
                            principal,
                            &outgoing,
                            Some(sender_device_id),
                        ),
                        payload,
                    }
                    .json();
                    state
                        .connections
                        .deliver(sender_identity_id, sender_device_id, &event);
                }
                Ok(_) => {}
                Err(error) => {
                    let (code, message) = call_error_code(error);
                    send_call_error(outbound, code, message);
                }
            }
        }
        "call_accept" => {
            match state
                .calls
                .accept(&envelope, principal.identity_id, principal.device_id)
            {
                Ok(CallOutcome::Accepted {
                    sender_identity_id,
                    sender_device_id,
                    recipient_identity_id,
                    recipient_device_id: _,
                    cancelled_devices,
                }) => {
                    let mut outgoing = envelope.clone();
                    outgoing.recipient_identity_id = sender_identity_id;
                    outgoing.recipient_device_id = Some(sender_device_id);
                    let accept = ServerEvent::CallAccept {
                        envelope: call_server_envelope(
                            principal,
                            &outgoing,
                            Some(sender_device_id),
                        ),
                        payload: payload.clone(),
                    }
                    .json();
                    state
                        .connections
                        .deliver(sender_identity_id, sender_device_id, &accept);
                    for cancelled_device in cancelled_devices {
                        let mut cancelled_route = envelope.clone();
                        cancelled_route.recipient_identity_id = recipient_identity_id;
                        cancelled_route.recipient_device_id = Some(cancelled_device);
                        let cancelled = ServerEvent::CallInvitationCancelled {
                            envelope: call_server_envelope(
                                principal,
                                &cancelled_route,
                                Some(cancelled_device),
                            ),
                            payload: None,
                        }
                        .json();
                        state.connections.deliver(
                            recipient_identity_id,
                            cancelled_device,
                            &cancelled,
                        );
                    }
                }
                Ok(_) => {}
                Err(error) => {
                    let (code, message) = call_error_code(error);
                    send_call_error(outbound, code, message);
                }
            }
        }
        "call_reject" => {
            match state
                .calls
                .reject(&envelope, principal.identity_id, principal.device_id)
            {
                Ok(CallOutcome::Rejected {
                    sender_identity_id,
                    sender_device_id,
                }) => {
                    let mut outgoing = envelope.clone();
                    outgoing.recipient_identity_id = sender_identity_id;
                    outgoing.recipient_device_id = Some(sender_device_id);
                    let event = ServerEvent::CallReject {
                        envelope: call_server_envelope(
                            principal,
                            &outgoing,
                            Some(sender_device_id),
                        ),
                        payload,
                    }
                    .json();
                    state
                        .connections
                        .deliver(sender_identity_id, sender_device_id, &event);
                }
                Ok(CallOutcome::RejectedPending) => {}
                Ok(_) => {}
                Err(error) => {
                    let (code, message) = call_error_code(error);
                    send_call_error(outbound, code, message);
                }
            }
        }
        "call_busy" => match state
            .calls
            .busy(&envelope, principal.identity_id, principal.device_id)
        {
            Ok(CallOutcome::Busy {
                sender_identity_id,
                sender_device_id,
            }) => {
                let mut outgoing = envelope.clone();
                outgoing.recipient_identity_id = sender_identity_id;
                outgoing.recipient_device_id = Some(sender_device_id);
                let event = ServerEvent::CallBusy {
                    envelope: call_server_envelope(principal, &outgoing, Some(sender_device_id)),
                    payload,
                }
                .json();
                state
                    .connections
                    .deliver(sender_identity_id, sender_device_id, &event);
            }
            Ok(CallOutcome::BusyPending) => {}
            Ok(_) => {}
            Err(error) => {
                let (code, message) = call_error_code(error);
                send_call_error(outbound, code, message);
            }
        },
        "call_offer" | "call_answer" | "ice_candidate" => {
            match state.calls.relay(
                &envelope,
                principal.identity_id,
                principal.device_id,
                payload.clone(),
            ) {
                Ok(CallOutcome::Relayed {
                    recipient_identity_id,
                    recipient_device_id,
                    payload,
                }) => {
                    let mut routed = envelope.clone();
                    routed.recipient_identity_id = recipient_identity_id;
                    routed.recipient_device_id = Some(recipient_device_id);
                    let event = match event_name {
                        "call_offer" => ServerEvent::CallOffer {
                            envelope: call_server_envelope(
                                principal,
                                &routed,
                                Some(recipient_device_id),
                            ),
                            payload,
                        }
                        .json(),
                        "call_answer" => ServerEvent::CallAnswer {
                            envelope: call_server_envelope(
                                principal,
                                &routed,
                                Some(recipient_device_id),
                            ),
                            payload,
                        }
                        .json(),
                        _ => ServerEvent::IceCandidate {
                            envelope: call_server_envelope(
                                principal,
                                &routed,
                                Some(recipient_device_id),
                            ),
                            payload,
                        }
                        .json(),
                    };
                    state
                        .connections
                        .deliver(recipient_identity_id, recipient_device_id, &event);
                }
                Ok(_) => {}
                Err(error) => {
                    let (code, message) = call_error_code(error);
                    send_call_error(outbound, code, message);
                }
            }
        }
        "call_heartbeat" => {
            match state.calls.heartbeat(
                &envelope,
                principal.identity_id,
                principal.device_id,
                now_millis(),
            ) {
                Ok(CallOutcome::Heartbeat) => {}
                Ok(_) => {}
                Err(error) => {
                    let (code, message) = call_error_code(error);
                    send_call_error(outbound, code, message);
                }
            }
        }
        "call_connected" => {
            match state.calls.connected(
                &envelope,
                principal.identity_id,
                principal.device_id,
                now_millis(),
            ) {
                Ok(CallOutcome::Connected {
                    recipient_identity_id,
                    recipient_device_id,
                }) => {
                    let mut routed = envelope.clone();
                    routed.recipient_identity_id = recipient_identity_id;
                    routed.recipient_device_id = Some(recipient_device_id);
                    let event = ServerEvent::CallConnected {
                        envelope: call_server_envelope(
                            principal,
                            &routed,
                            Some(recipient_device_id),
                        ),
                    }
                    .json();
                    state
                        .connections
                        .deliver(recipient_identity_id, recipient_device_id, &event);
                }
                Ok(_) => {}
                Err(error) => {
                    let (code, message) = call_error_code(error);
                    send_call_error(outbound, code, message);
                }
            }
        }
        "call_end" => {
            match state
                .calls
                .end(&envelope, principal.identity_id, principal.device_id)
            {
                Ok(CallOutcome::Ended {
                    recipient_identity_id,
                    recipient_device_id,
                }) => {
                    let mut routed = envelope.clone();
                    routed.recipient_identity_id = recipient_identity_id;
                    routed.recipient_device_id = Some(recipient_device_id);
                    let event = ServerEvent::CallEnd {
                        envelope: call_server_envelope(
                            principal,
                            &routed,
                            Some(recipient_device_id),
                        ),
                        payload,
                    }
                    .json();
                    state
                        .connections
                        .deliver(recipient_identity_id, recipient_device_id, &event);
                }
                Ok(_) => {}
                Err(error) => {
                    let (code, message) = call_error_code(error);
                    send_call_error(outbound, code, message);
                }
            }
        }
        "call_cancel" => {
            match state
                .calls
                .cancel(&envelope, principal.identity_id, principal.device_id)
            {
                Ok(CallOutcome::Cancelled {
                    recipient_identity_id,
                    recipient_devices,
                }) => {
                    let mut routed = envelope.clone();
                    routed.recipient_identity_id = recipient_identity_id;
                    let event = ServerEvent::CallCancel {
                        envelope: call_server_envelope(principal, &routed, None),
                        payload: payload.clone(),
                    }
                    .json();
                    for recipient_device_id in recipient_devices {
                        state.connections.deliver(
                            recipient_identity_id,
                            recipient_device_id,
                            &event,
                        );
                    }
                }
                Ok(_) => {}
                Err(error) => {
                    let (code, message) = call_error_code(error);
                    send_call_error(outbound, code, message);
                }
            }
        }
        "call_termination_ack" => {
            match state.calls.acknowledge_termination(
                &envelope,
                principal.identity_id,
                principal.device_id,
            ) {
                Ok(CallOutcome::TerminationAcknowledged {
                    sender_identity_id,
                    sender_device_id,
                }) => {
                    let mut routed = envelope.clone();
                    routed.recipient_identity_id = sender_identity_id;
                    routed.recipient_device_id = Some(sender_device_id);
                    let event = ServerEvent::CallTerminationAck {
                        envelope: call_server_envelope(principal, &routed, Some(sender_device_id)),
                    }
                    .json();
                    state
                        .connections
                        .deliver(sender_identity_id, sender_device_id, &event);
                }
                Ok(CallOutcome::TerminationAckPending) => {}
                Ok(_) => {}
                Err(error) => {
                    let (code, message) = call_error_code(error);
                    send_call_error(outbound, code, message);
                }
            }
        }
        "call_timeout" => {
            match state.calls.timeout(
                &envelope,
                principal.identity_id,
                principal.device_id,
                now_millis(),
            ) {
                Ok(CallOutcome::TimedOut {
                    sender_identity_id,
                    sender_device_id,
                    recipient_identity_id,
                    recipient_device_id,
                }) => {
                    let (target_identity_id, target_device_id) = if principal.identity_id
                        == sender_identity_id
                        && principal.device_id == sender_device_id
                    {
                        (recipient_identity_id, recipient_device_id)
                    } else {
                        (sender_identity_id, Some(sender_device_id))
                    };
                    let mut routed = envelope.clone();
                    routed.recipient_identity_id = target_identity_id;
                    routed.recipient_device_id = target_device_id;
                    let event = ServerEvent::CallTimeout {
                        envelope: call_server_envelope(principal, &routed, target_device_id),
                        payload,
                    }
                    .json();
                    if let Some(target_device_id) = target_device_id {
                        state
                            .connections
                            .deliver(target_identity_id, target_device_id, &event);
                    } else {
                        state
                            .connections
                            .deliver_identity(target_identity_id, &event);
                    }
                }
                Ok(_) => {}
                Err(error) => {
                    let (code, message) = call_error_code(error);
                    send_call_error(outbound, code, message);
                }
            }
        }
        _ => send_call_error(
            outbound,
            "call_protocol_invalid",
            "El evento de llamada no está soportado",
        ),
    }
}

fn handle_client_event(
    state: &AppState,
    principal: &Principal,
    raw: &str,
    outbound: &mpsc::Sender<String>,
) -> Result<(), ()> {
    let event: ClientEvent = serde_json::from_str(raw).map_err(|_| ())?;
    if raw.len() > state.settings.max_message_bytes
        && !matches!(
            &event,
            ClientEvent::ProfileAvatarState {
                image_bytes: Some(_),
                ..
            }
        )
    {
        return Err(());
    }
    match event {
        ClientEvent::CallInvite { envelope, payload } => {
            handle_call_event(state, principal, "call_invite", envelope, payload, outbound);
        }
        ClientEvent::CallRinging { envelope, payload } => {
            handle_call_event(
                state,
                principal,
                "call_ringing",
                envelope,
                payload,
                outbound,
            );
        }
        ClientEvent::CallAccept { envelope, payload } => {
            handle_call_event(state, principal, "call_accept", envelope, payload, outbound);
        }
        ClientEvent::CallReject { envelope, payload } => {
            handle_call_event(state, principal, "call_reject", envelope, payload, outbound);
        }
        ClientEvent::CallBusy { envelope, payload } => {
            handle_call_event(state, principal, "call_busy", envelope, payload, outbound);
        }
        ClientEvent::CallOffer { envelope, payload } => {
            handle_call_event(state, principal, "call_offer", envelope, payload, outbound);
        }
        ClientEvent::CallAnswer { envelope, payload } => {
            handle_call_event(state, principal, "call_answer", envelope, payload, outbound);
        }
        ClientEvent::IceCandidate { envelope, payload } => {
            handle_call_event(
                state,
                principal,
                "ice_candidate",
                envelope,
                payload,
                outbound,
            );
        }
        ClientEvent::CallEnd { envelope, payload } => {
            handle_call_event(state, principal, "call_end", envelope, payload, outbound);
        }
        ClientEvent::CallCancel { envelope, payload } => {
            handle_call_event(state, principal, "call_cancel", envelope, payload, outbound);
        }
        ClientEvent::CallTerminationAck { envelope } => {
            handle_call_event(
                state,
                principal,
                "call_termination_ack",
                envelope,
                None,
                outbound,
            );
        }
        ClientEvent::CallTimeout { envelope, payload } => {
            handle_call_event(
                state,
                principal,
                "call_timeout",
                envelope,
                payload,
                outbound,
            );
        }
        ClientEvent::CallHeartbeat { envelope } => {
            handle_call_event(state, principal, "call_heartbeat", envelope, None, outbound);
        }
        ClientEvent::CallConnected { envelope } => {
            handle_call_event(state, principal, "call_connected", envelope, None, outbound);
        }
        ClientEvent::DeleteMessage {
            message_id,
            conversation_id,
            recipient_identity_id,
            client_created_at,
        } => {
            let now = now_millis();
            if !principal.can_send {
                send_error(
                    outbound,
                    "forbidden",
                    "El token no permite eliminar mensajes",
                );
                return Ok(());
            }
            if conversation_id.trim().is_empty()
                || conversation_id.len() > 200
                || recipient_identity_id == principal.identity_id
                || !is_within_message_delete_window(client_created_at, now)
            {
                send_error(
                    outbound,
                    "invalid_message_deletion",
                    "La solicitud de eliminación no es válida o superó las 60 horas",
                );
                return Ok(());
            }
            let deletion = ServerEvent::MessageDeleted {
                message_id,
                conversation_id,
                sender_identity_id: principal.identity_id,
                sender_device_id: principal.device_id,
                recipient_identity_id,
                client_created_at,
                deleted_at: now,
            }
            .json();
            state
                .connections
                .deliver_identity(principal.identity_id, &deletion);
            let recipient_notified = state
                .connections
                .deliver_identity(recipient_identity_id, &deletion);
            let acknowledgment = ServerEvent::MessageDeletionAck {
                message_id,
                status: if recipient_notified == 0 {
                    "recipient_offline"
                } else {
                    "sent"
                },
            }
            .json();
            let _ = outbound.try_send(acknowledgment);
        }
        ClientEvent::ConfirmMessageDeletion {
            message_id,
            sender_identity_id,
            client_created_at,
            deleted_at,
            status,
            diagnostic,
        } => {
            if !principal.can_send
                || sender_identity_id == principal.identity_id
                || !is_within_message_delete_window(client_created_at, deleted_at)
                || !matches!(
                    status.as_str(),
                    "deleted"
                        | "conversation_not_found"
                        | "message_mismatch"
                        | "expired"
                        | "apply_failed"
                )
                || diagnostic.as_ref().is_some_and(|detail| {
                    detail.len() > 256 || detail.chars().any(char::is_control)
                })
            {
                send_error(
                    outbound,
                    "invalid_message_deletion_confirmation",
                    "La confirmación de eliminación no es válida",
                );
                return Ok(());
            }
            let confirmation = ServerEvent::MessageDeletionConfirmation {
                message_id,
                sender_identity_id,
                recipient_identity_id: principal.identity_id,
                client_created_at,
                deleted_at,
                status,
                diagnostic,
            }
            .json();
            state
                .connections
                .deliver_identity(sender_identity_id, &confirmation);
        }
        ClientEvent::ProfileAvatarPolicyUpdate { policy, signature } => {
            if !principal.can_profile {
                send_error(
                    outbound,
                    "forbidden",
                    "El token no permite sincronizar perfiles",
                );
                return Ok(());
            }
            let mut policy_recipients = state
                .profile_metadata
                .authorized_recipients(&policy.owner_identity_ref);
            match state
                .profile_metadata
                .accept_policy(principal, policy.clone(), &signature)
            {
                Ok(update) => {
                    let status = match update {
                        crate::profile::MetadataUpdate::Accepted { .. } => "accepted",
                        crate::profile::MetadataUpdate::Duplicate => "duplicate",
                    };
                    policy_recipients.extend(policy.recipient_identity_refs.iter().cloned());
                    policy_recipients.sort();
                    policy_recipients.dedup();
                    policy_recipients.retain(|recipient| recipient != &policy.owner_identity_ref);
                    let event = ServerEvent::ProfileAvatarPolicyUpdate {
                        owner_identity_id: principal.identity_id,
                        owner_user_id: principal.user_id.clone(),
                        policy,
                        signature,
                    }
                    .json();
                    state
                        .connections
                        .deliver_identity(principal.identity_id, &event);
                    for recipient in policy_recipients {
                        state.connections.deliver_identity_ref(&recipient, &event);
                    }
                    let _ =
                        outbound.try_send(ServerEvent::ProfileAvatarPolicyResult { status }.json());
                }
                Err(error) => {
                    tracing::warn!(
                        event = "PROFILE_AVATAR_POLICY_REJECTED",
                        identity_ref = ?principal.identity_ref,
                        reason = %error
                    );
                    if let Some((current_policy, current_signature)) = state
                        .profile_metadata
                        .signed_policy(principal.identity_ref.as_deref().unwrap_or_default())
                    {
                        let event = ServerEvent::ProfileAvatarPolicyUpdate {
                            owner_identity_id: principal.identity_id,
                            owner_user_id: principal.user_id.clone(),
                            policy: current_policy,
                            signature: current_signature,
                        }
                        .json();
                        let _ = outbound.try_send(event);
                    }
                    send_error(
                        outbound,
                        "profile_policy_rejected",
                        "La política de perfil no es válida",
                    );
                }
            }
        }
        ClientEvent::ProfileNamePublish {
            username,
            recipient_identity_refs,
        } => {
            let Some(owner_identity_ref) = principal.identity_ref.as_deref() else {
                send_error(
                    outbound,
                    "forbidden",
                    "La identidad autenticada no tiene referencia global",
                );
                return Ok(());
            };
            let Some(owner_user_id) = principal.user_id.as_ref() else {
                send_error(outbound, "forbidden", "La cuenta autenticada no es válida");
                return Ok(());
            };
            if !principal.can_profile
                || !valid_profile_identity_ref(owner_identity_ref)
                || !valid_public_username(&username)
                || recipient_identity_refs.len() > 1_000
                || recipient_identity_refs
                    .iter()
                    .any(|identity_ref| !valid_profile_identity_ref(identity_ref))
            {
                send_error(
                    outbound,
                    "invalid_profile_name",
                    "La actualización del nombre de perfil no es válida",
                );
                return Ok(());
            }

            let event = ServerEvent::ProfileNameUpdated {
                owner_identity_id: principal.identity_id,
                owner_user_id: owner_user_id.clone(),
                owner_identity_ref: owner_identity_ref.to_owned(),
                username,
                updated_at: now_millis(),
            }
            .json();
            state
                .connections
                .deliver_identity(principal.identity_id, &event);
            let mut recipients = recipient_identity_refs;
            recipients.sort();
            recipients.dedup();
            recipients.retain(|identity_ref| identity_ref != owner_identity_ref);
            let queued_recipients = recipients
                .iter()
                .map(|identity_ref| state.connections.deliver_identity_ref(identity_ref, &event))
                .sum();
            let _ = outbound.try_send(
                ServerEvent::ProfileNameUpdateResult {
                    status: "accepted",
                    queued_recipients,
                }
                .json(),
            );
        }
        ClientEvent::ContactNamesSyncRequest { request_id } => {
            if !principal.can_profile {
                send_error(
                    outbound,
                    "forbidden",
                    "El dispositivo no puede sincronizar nombres de contactos",
                );
                return Ok(());
            }
            let event = ServerEvent::ContactNamesSyncRequest {
                request_id,
                requester_identity_id: principal.identity_id,
                requester_device_id: principal.device_id,
            }
            .json();
            state
                .connections
                .deliver_identity(principal.identity_id, &event);
        }
        ClientEvent::ContactNamesSyncState {
            request_id,
            contacts,
        } => {
            let mut seen_contact_ids = std::collections::HashSet::new();
            if !principal.can_profile
                || contacts.len() > MAX_CONTACT_NAME_ENTRIES
                || contacts.iter().any(|contact| {
                    contact.contact_identity_id == principal.identity_id
                        || contact
                            .contact_identity_ref
                            .as_ref()
                            .is_some_and(|identity_ref| !valid_profile_identity_ref(identity_ref))
                        || contact.local_name.as_ref().is_some_and(|local_name| {
                            local_name.trim().is_empty()
                                || local_name.chars().count() > MAX_LOCAL_CONTACT_NAME_CHARS
                                || local_name.chars().any(char::is_control)
                        })
                        || !seen_contact_ids.insert(contact.contact_identity_id)
                })
            {
                send_error(
                    outbound,
                    "invalid_contact_names",
                    "La lista de nombres guardados no es válida",
                );
                return Ok(());
            }
            let event = ServerEvent::ContactNamesSyncState {
                request_id,
                owner_identity_id: principal.identity_id,
                contacts,
            }
            .json();
            state
                .connections
                .deliver_identity(principal.identity_id, &event);
        }
        ClientEvent::ProfileAvatarPublish {
            manifest,
            signature,
        } => {
            if !principal.can_profile {
                send_error(
                    outbound,
                    "forbidden",
                    "El token no permite sincronizar perfiles",
                );
                return Ok(());
            }
            match state
                .profile_metadata
                .accept_manifest(principal, manifest.clone(), &signature)
            {
                Ok(update) => {
                    let status = match update {
                        crate::profile::MetadataUpdate::Accepted { .. } => "accepted",
                        crate::profile::MetadataUpdate::Duplicate => "duplicate",
                    };
                    if let Some((policy, policy_signature)) =
                        state.profile_metadata.signed_policy(&manifest.identity_ref)
                    {
                        let event = ServerEvent::ProfileAvatarUpdated {
                            owner_identity_id: principal.identity_id,
                            owner_user_id: principal.user_id.clone(),
                            manifest: manifest.clone(),
                            signature: signature.clone(),
                            policy,
                            policy_signature,
                        }
                        .json();
                        state
                            .connections
                            .deliver_identity(principal.identity_id, &event);
                        for recipient in state
                            .profile_metadata
                            .authorized_recipients(&manifest.identity_ref)
                        {
                            state.connections.deliver_identity_ref(&recipient, &event);
                        }
                    }
                    let _ = outbound.try_send(
                        ServerEvent::ProfileAvatarResult {
                            request_id: manifest.update_id,
                            status,
                        }
                        .json(),
                    );
                }
                Err(error) => {
                    tracing::warn!(
                        event = "PROFILE_AVATAR_MANIFEST_REJECTED",
                        identity_ref = %manifest.identity_ref,
                        avatar_version = manifest.avatar_version,
                        reason = %error
                    );
                    if let (
                        Some((current_manifest, current_signature)),
                        Some((current_policy, policy_signature)),
                    ) = (
                        state
                            .profile_metadata
                            .signed_manifest(&manifest.identity_ref),
                        state.profile_metadata.signed_policy(&manifest.identity_ref),
                    ) {
                        let event = ServerEvent::ProfileAvatarUpdated {
                            owner_identity_id: principal.identity_id,
                            owner_user_id: principal.user_id.clone(),
                            manifest: current_manifest,
                            signature: current_signature,
                            policy: current_policy,
                            policy_signature,
                        }
                        .json();
                        let _ = outbound.try_send(event);
                    }
                    send_error(
                        outbound,
                        "profile_manifest_rejected",
                        "El manifiesto de perfil no es válido o está en conflicto",
                    );
                }
            }
        }
        ClientEvent::ProfileAvatarSyncRequest {
            request_id,
            owner_identity_ref,
            known_version,
            known_manifest_hash,
        } => {
            if !principal.can_profile
                || !valid_profile_identity_ref(&owner_identity_ref)
                || (!known_manifest_hash.is_empty() && !valid_profile_hash(&known_manifest_hash))
            {
                send_error(
                    outbound,
                    "invalid_profile_sync",
                    "La solicitud de sincronización no es válida",
                );
                return Ok(());
            }
            let Some(requester_identity_ref) = principal.identity_ref.as_ref() else {
                send_error(
                    outbound,
                    "forbidden",
                    "La identidad autenticada no tiene referencia global",
                );
                return Ok(());
            };
            if !state
                .profile_metadata
                .is_authorized_or_owner(&owner_identity_ref, requester_identity_ref)
            {
                let _ = outbound.try_send(
                    ServerEvent::ProfileAvatarSyncStatus {
                        request_id,
                        status: "not_authorized",
                    }
                    .json(),
                );
                return Ok(());
            }
            if known_version > 0
                && state.profile_metadata.manifest_matches(
                    &owner_identity_ref,
                    known_version,
                    &known_manifest_hash,
                )
            {
                let _ = outbound.try_send(
                    ServerEvent::ProfileAvatarSyncStatus {
                        request_id,
                        status: "current",
                    }
                    .json(),
                );
                return Ok(());
            }
            let request = ServerEvent::ProfileAvatarSyncRequest {
                request_id,
                requester_identity_ref: requester_identity_ref.clone(),
                requester_identity_id: principal.identity_id,
                requester_device_id: principal.device_id,
                known_version,
                known_manifest_hash,
            }
            .json();
            if !state.profile_metadata.add_sync_request(
                request_id,
                PendingProfileSync {
                    owner_identity_ref: owner_identity_ref.clone(),
                    requester_identity_id: principal.identity_id,
                    requester_device_id: principal.device_id,
                    requester_identity_ref: requester_identity_ref.clone(),
                    created_at: std::time::Instant::now(),
                },
            ) {
                send_error(outbound, "duplicate_profile_sync", "La solicitud ya existe");
                return Ok(());
            }
            if state
                .connections
                .deliver_identity_ref(&owner_identity_ref, &request)
                == 0
            {
                state.profile_metadata.take_sync_request(request_id);
                let _ = outbound.try_send(
                    ServerEvent::ProfileAvatarSyncStatus {
                        request_id,
                        status: "owner_offline",
                    }
                    .json(),
                );
            }
        }
        ClientEvent::ProfileAvatarState {
            request_id,
            manifest,
            signature,
            image_bytes,
        } => {
            if !principal.can_profile {
                send_error(
                    outbound,
                    "forbidden",
                    "El token no permite sincronizar perfiles",
                );
                return Ok(());
            }
            let Some(request) = state.profile_metadata.sync_request(request_id) else {
                send_error(
                    outbound,
                    "unknown_profile_sync",
                    "La solicitud expiró o no existe",
                );
                return Ok(());
            };
            if request.owner_identity_ref != manifest.identity_ref
                || request.owner_identity_ref
                    != principal.identity_ref.as_deref().unwrap_or_default()
                || !state.profile_metadata.is_authorized_or_owner(
                    &request.owner_identity_ref,
                    &request.requester_identity_ref,
                )
            {
                send_error(
                    outbound,
                    "forbidden",
                    "La respuesta de perfil no está autorizada",
                );
                return Ok(());
            }
            if let Some(encoded) = image_bytes.as_deref() {
                let max_encoded_bytes = (MAX_AVATAR_BYTES as usize + 2) / 3 * 4;
                if encoded.len() > max_encoded_bytes {
                    send_error(
                        outbound,
                        "invalid_profile_image",
                        "La foto supera el tamaño máximo permitido",
                    );
                    return Ok(());
                }
                let decoded = match URL_SAFE_NO_PAD.decode(encoded) {
                    Ok(bytes) => bytes,
                    Err(_) => {
                        send_error(
                            outbound,
                            "invalid_profile_image",
                            "Los bytes de la foto no están codificados correctamente",
                        );
                        return Ok(());
                    }
                };
                if manifest.validate_image_bytes(&decoded).is_err() {
                    send_error(
                        outbound,
                        "invalid_profile_image",
                        "La foto no coincide con el manifiesto firmado",
                    );
                    return Ok(());
                }
            }
            if let Err(error) =
                state
                    .profile_metadata
                    .accept_manifest(principal, manifest.clone(), &signature)
            {
                tracing::warn!(
                    event = "PROFILE_AVATAR_SYNC_RESPONSE_REJECTED",
                    request_id = %request_id,
                    reason = %error
                );
                send_error(
                    outbound,
                    "profile_manifest_rejected",
                    "El manifiesto de perfil no es válido o está en conflicto",
                );
                return Ok(());
            }
            let Some((policy, policy_signature)) = state
                .profile_metadata
                .signed_policy(&request.owner_identity_ref)
            else {
                send_error(
                    outbound,
                    "missing_profile_policy",
                    "No existe una política válida",
                );
                return Ok(());
            };
            let Some(request) = state.profile_metadata.take_sync_request(request_id) else {
                send_error(
                    outbound,
                    "unknown_profile_sync",
                    "La solicitud expiró o no existe",
                );
                return Ok(());
            };
            let event = ServerEvent::ProfileAvatarState {
                request_id,
                owner_identity_id: principal.identity_id,
                owner_user_id: principal.user_id.clone(),
                manifest,
                signature,
                policy,
                policy_signature,
                image_bytes,
            }
            .json();
            if state.connections.deliver(
                request.requester_identity_id,
                request.requester_device_id,
                &event,
            ) == 0
            {
                send_error(
                    outbound,
                    "requester_offline",
                    "El solicitante ya no está conectado",
                );
            } else {
                let _ = outbound.try_send(
                    ServerEvent::ProfileAvatarResult {
                        request_id,
                        status: "delivered",
                    }
                    .json(),
                );
            }
        }
        ClientEvent::FileTransferStart {
            transfer_id,
            conversation_id,
            recipient_identity_id,
            recipient_device_id,
            file_name,
            mime_type,
            file_size,
            total_chunks,
            chunk_size,
            file_sha256,
            client_created_at,
        } => handle_file_transfer_offer(
            state,
            principal,
            FileTransferMetadata {
                transfer_id,
                conversation_id,
                recipient_identity_id,
                recipient_device_id,
                file_name,
                mime_type,
                file_size,
                total_chunks,
                chunk_size,
                file_sha256,
                client_created_at,
            },
            false,
            outbound,
        ),
        ClientEvent::FileTransferResume {
            transfer_id,
            conversation_id,
            recipient_identity_id,
            recipient_device_id,
            file_name,
            mime_type,
            file_size,
            total_chunks,
            chunk_size,
            file_sha256,
            client_created_at,
        } => handle_file_transfer_offer(
            state,
            principal,
            FileTransferMetadata {
                transfer_id,
                conversation_id,
                recipient_identity_id,
                recipient_device_id,
                file_name,
                mime_type,
                file_size,
                total_chunks,
                chunk_size,
                file_sha256,
                client_created_at,
            },
            true,
            outbound,
        ),
        ClientEvent::FileTransferAccept {
            transfer_id,
            sender_identity_id,
            received_chunks,
        } => {
            if !principal.can_send {
                send_error(outbound, "forbidden", "File transfer is not permitted");
                return Ok(());
            }
            let Some(pending) = state.file_transfers.get(transfer_id) else {
                send_transfer_error(outbound, transfer_id, "rejected_unknown_transfer");
                return Ok(());
            };
            if sender_identity_id != pending.sender_identity_id
                || pending.metadata.recipient_identity_id != principal.identity_id
                || pending.metadata.recipient_device_id != principal.device_id
            {
                send_transfer_error(outbound, transfer_id, "rejected_forbidden");
                return Ok(());
            }
            if received_chunks.len() > pending.metadata.total_chunks as usize
                || received_chunks
                    .iter()
                    .any(|index| *index >= pending.metadata.total_chunks)
                || received_chunks
                    .iter()
                    .copied()
                    .collect::<std::collections::HashSet<_>>()
                    .len()
                    != received_chunks.len()
            {
                send_transfer_error(outbound, transfer_id, "rejected_invalid");
                return Ok(());
            }
            if pending
                .accepted_receiver
                .is_some_and(|receiver| receiver != (principal.identity_id, principal.device_id))
            {
                send_transfer_error(outbound, transfer_id, "rejected_forbidden");
                return Ok(());
            }
            let active = match state.file_transfers.accept(
                transfer_id,
                principal.identity_id,
                principal.device_id,
            ) {
                Ok(active) => active,
                Err(error) => {
                    send_transfer_error(outbound, transfer_id, transfer_error_code(error));
                    return Ok(());
                }
            };
            let event = ServerEvent::FileTransferAccept {
                transfer_id,
                recipient_identity_id: principal.identity_id,
                recipient_device_id: principal.device_id,
                received_chunks,
            }
            .json();
            if state
                .connections
                .deliver(active.sender_identity_id, active.sender_device_id, &event)
                == 0
            {
                send_error(outbound, "sender_offline", "The sender is not connected");
            }
        }
        ClientEvent::FileChunkAck {
            transfer_id,
            chunk_index,
            chunk_sha256,
        } => {
            if !principal.can_send || !is_lower_sha256(&chunk_sha256) {
                send_transfer_error(outbound, transfer_id, "rejected_invalid");
                return Ok(());
            }
            let active = match state.file_transfers.acknowledge_chunk(
                transfer_id,
                principal.identity_id,
                principal.device_id,
                chunk_index,
                &chunk_sha256,
            ) {
                Ok(active) => active,
                Err(error) => {
                    send_transfer_error(outbound, transfer_id, transfer_error_code(error));
                    return Ok(());
                }
            };
            let event = ServerEvent::FileChunkAck {
                transfer_id,
                recipient_identity_id: principal.identity_id,
                recipient_device_id: principal.device_id,
                chunk_index,
                chunk_sha256,
            }
            .json();
            if state
                .connections
                .deliver(active.sender_identity_id, active.sender_device_id, &event)
                == 0
            {
                send_error(outbound, "sender_offline", "The sender is not connected");
            }
        }
        ClientEvent::FileTransferComplete {
            transfer_id,
            file_sha256,
        } => {
            if !principal.can_send {
                send_transfer_error(outbound, transfer_id, "rejected_forbidden");
                return Ok(());
            }
            let active = match state.file_transfers.authorize_receiver(
                transfer_id,
                principal.identity_id,
                principal.device_id,
            ) {
                Ok(active) => active,
                Err(error) => {
                    send_transfer_error(outbound, transfer_id, transfer_error_code(error));
                    return Ok(());
                }
            };
            if file_sha256 != active.metadata.file_sha256 {
                send_transfer_error(outbound, transfer_id, "rejected_invalid");
                return Ok(());
            }
            if !active.in_flight_chunks.is_empty() {
                send_transfer_error(outbound, transfer_id, "rejected_chunks_in_flight");
                return Ok(());
            }
            let active = match state.file_transfers.remove_receiver_transfer(
                transfer_id,
                principal.identity_id,
                principal.device_id,
            ) {
                Ok(active) => active,
                Err(error) => {
                    send_transfer_error(outbound, transfer_id, transfer_error_code(error));
                    return Ok(());
                }
            };
            state.presence.release(
                active.sender_identity_id,
                active.sender_device_id,
                active.metadata.recipient_identity_id,
                active.metadata.recipient_device_id,
                transfer_id,
            );
            let event = ServerEvent::FileTransferComplete {
                transfer_id,
                recipient_identity_id: principal.identity_id,
                recipient_device_id: principal.device_id,
                file_sha256,
            }
            .json();
            if state
                .connections
                .deliver(active.sender_identity_id, active.sender_device_id, &event)
                == 0
            {
                send_error(outbound, "sender_offline", "The sender is not connected");
            }
        }
        ClientEvent::FileTransferCancel { transfer_id } => {
            if !principal.can_send {
                send_transfer_error(outbound, transfer_id, "rejected_forbidden");
                return Ok(());
            }
            let Some(active) = state.file_transfers.get(transfer_id) else {
                send_transfer_error(outbound, transfer_id, "rejected_unknown_transfer");
                return Ok(());
            };
            let is_sender = active.sender_identity_id == principal.identity_id
                && active.sender_device_id == principal.device_id;
            let is_receiver = active.metadata.recipient_identity_id == principal.identity_id
                && active.metadata.recipient_device_id == principal.device_id;
            let removed = if is_sender {
                state.file_transfers.remove_sender_transfer(
                    transfer_id,
                    principal.identity_id,
                    principal.device_id,
                )
            } else if is_receiver {
                state.file_transfers.remove_receiver_transfer(
                    transfer_id,
                    principal.identity_id,
                    principal.device_id,
                )
            } else {
                Err(TransferError::Unauthorized)
            };
            match removed {
                Ok(active) => {
                    state.presence.release(
                        active.sender_identity_id,
                        active.sender_device_id,
                        active.metadata.recipient_identity_id,
                        active.metadata.recipient_device_id,
                        transfer_id,
                    );
                    let event = ServerEvent::FileTransferCancel { transfer_id }.json();
                    let delivered = if is_sender {
                        match active.accepted_receiver {
                            Some((recipient_identity_id, recipient_device_id)) => state
                                .connections
                                .deliver(recipient_identity_id, recipient_device_id, &event),
                            None => state
                                .connections
                                .deliver_identity(active.metadata.recipient_identity_id, &event),
                        }
                    } else {
                        state.connections.deliver(
                            active.sender_identity_id,
                            active.sender_device_id,
                            &event,
                        )
                    };
                    if delivered == 0 {
                        send_error(
                            outbound,
                            if is_sender {
                                "recipient_offline"
                            } else {
                                "sender_offline"
                            },
                            "File transfer cancellation could not be delivered",
                        );
                    }
                }
                Err(error) => {
                    send_transfer_error(outbound, transfer_id, transfer_error_code(error));
                }
            }
        }
        ClientEvent::FileTransferError {
            transfer_id,
            code,
            message,
        } => {
            if !principal.can_send
                || code.is_empty()
                || code.len() > 64
                || !code
                    .bytes()
                    .all(|byte| byte.is_ascii_lowercase() || byte.is_ascii_digit() || byte == b'_')
                || message.len() > 256
                || message.chars().any(char::is_control)
            {
                send_transfer_error(outbound, transfer_id, "rejected_invalid");
                return Ok(());
            }
            let Some(active) = state.file_transfers.get(transfer_id) else {
                send_transfer_error(outbound, transfer_id, "rejected_unknown_transfer");
                return Ok(());
            };
            let event = ServerEvent::FileTransferError {
                transfer_id,
                code,
                message,
            }
            .json();
            let is_sender = active.sender_identity_id == principal.identity_id
                && active.sender_device_id == principal.device_id;
            let is_receiver = active.metadata.recipient_identity_id == principal.identity_id
                && active.metadata.recipient_device_id == principal.device_id;
            let removed = if is_sender {
                state.file_transfers.remove_sender_transfer(
                    transfer_id,
                    principal.identity_id,
                    principal.device_id,
                )
            } else if is_receiver {
                state.file_transfers.remove_receiver_transfer(
                    transfer_id,
                    principal.identity_id,
                    principal.device_id,
                )
            } else {
                Err(TransferError::Unauthorized)
            };
            let active = match removed {
                Ok(active) => active,
                Err(error) => {
                    send_transfer_error(outbound, transfer_id, transfer_error_code(error));
                    return Ok(());
                }
            };
            state.presence.release(
                active.sender_identity_id,
                active.sender_device_id,
                active.metadata.recipient_identity_id,
                active.metadata.recipient_device_id,
                transfer_id,
            );
            if is_sender {
                match active.accepted_receiver {
                    Some((recipient_identity_id, recipient_device_id)) => {
                        state.connections.deliver(
                            recipient_identity_id,
                            recipient_device_id,
                            &event,
                        );
                    }
                    None => {
                        state
                            .connections
                            .deliver_identity(active.metadata.recipient_identity_id, &event);
                    }
                }
            } else {
                state.connections.deliver(
                    active.sender_identity_id,
                    active.sender_device_id,
                    &event,
                );
            }
        }
        ClientEvent::HistoryTransferRequest {
            transfer_id,
            recipient_identity_id,
            recipient_device_id,
            signature,
        } => {
            if !principal.can_send
                || recipient_identity_id != principal.identity_id
                || recipient_device_id == principal.device_id
                || !verify_history_signature(
                    principal,
                    &request_signing_bytes(
                        transfer_id,
                        principal.identity_id,
                        principal.device_id,
                        recipient_identity_id,
                        recipient_device_id,
                    ),
                    &signature,
                )
            {
                send_error(
                    outbound,
                    "history_transfer_forbidden",
                    "Solicitud de transferencia no autorizada",
                );
                return Ok(());
            }
            if state.connections.deliver(
                recipient_identity_id,
                recipient_device_id,
                &ServerEvent::HistoryTransferRequest {
                    transfer_id,
                    sender_identity_id: principal.identity_id,
                    sender_device_id: principal.device_id,
                    recipient_identity_id,
                    recipient_device_id,
                    signature,
                }
                .json(),
            ) == 0
            {
                send_error(
                    outbound,
                    "history_transfer_recipient_offline",
                    "El dispositivo Android no está conectado",
                );
            }
        }
        ClientEvent::HistoryTransferStart {
            transfer_id,
            snapshot_id,
            snapshot_cutoff_cursor,
            total_blocks,
            snapshot_hash,
            recipient_identity_id,
            recipient_device_id,
            signature,
        } => {
            let signature_bytes = start_signing_bytes(
                transfer_id,
                snapshot_id,
                &snapshot_cutoff_cursor,
                total_blocks,
                &snapshot_hash,
                principal.identity_id,
                principal.device_id,
                recipient_identity_id,
                recipient_device_id,
            );
            if !principal.can_send
                || !verify_history_signature(principal, &signature_bytes, &signature)
            {
                send_error(
                    outbound,
                    "history_transfer_forbidden",
                    "Inicio de transferencia no autorizado",
                );
                return Ok(());
            }
            if state
                .connections
                .connections_for_device(recipient_identity_id, recipient_device_id)
                == 0
            {
                send_error(
                    outbound,
                    "history_transfer_recipient_offline",
                    "El dispositivo Web no está conectado",
                );
                return Ok(());
            }
            let transfer = match state.history_transfers.register(
                transfer_id,
                snapshot_id,
                snapshot_cutoff_cursor.clone(),
                total_blocks,
                snapshot_hash.clone(),
                principal.identity_id,
                principal.device_id,
                recipient_identity_id,
                recipient_device_id,
            ) {
                Ok(transfer) => transfer,
                Err(_) => {
                    send_error(
                        outbound,
                        "history_transfer_rejected",
                        "Metadatos de transferencia inválidos o límite alcanzado",
                    );
                    return Ok(());
                }
            };
            if state.connections.deliver(
                transfer.recipient_identity_id,
                transfer.recipient_device_id,
                &ServerEvent::HistoryTransferOffer {
                    transfer_id,
                    snapshot_id,
                    snapshot_cutoff_cursor,
                    total_blocks,
                    snapshot_hash,
                    sender_identity_id: principal.identity_id,
                    sender_device_id: principal.device_id,
                    recipient_identity_id,
                    recipient_device_id,
                    signature,
                }
                .json(),
            ) == 0
            {
                state.history_transfers.remove(transfer_id);
                send_error(
                    outbound,
                    "history_transfer_recipient_offline",
                    "El dispositivo Web se desconectó",
                );
            }
        }
        ClientEvent::HistoryTransferBlock {
            transfer_id,
            snapshot_id,
            block_id,
            operation_id,
            block_index,
            total_blocks,
            block_hash,
            payload,
            signature,
        } => {
            let Some(transfer) = state.history_transfers.get(transfer_id) else {
                send_error(
                    outbound,
                    "history_transfer_expired",
                    "La transferencia no existe o expiró",
                );
                return Ok(());
            };
            let signature_bytes = block_signing_bytes(
                transfer_id,
                snapshot_id,
                &block_id,
                block_index,
                total_blocks,
                &block_hash,
            );
            let payload_bytes = URL_SAFE_NO_PAD.decode(&payload).unwrap_or_default();
            let invalid_block = if !principal.can_send {
                Some((
                    "history_transfer_forbidden",
                    "El dispositivo no puede enviar bloques de historial",
                ))
            } else if block_id != format!("{snapshot_id}:{block_index}") {
                Some((
                    "history_transfer_invalid_block_id",
                    "El ID del bloque no coincide",
                ))
            } else if operation_id != block_id {
                Some((
                    "history_transfer_invalid_operation_id",
                    "El operation_id no coincide con el ID del bloque",
                ))
            } else if total_blocks != transfer.total_blocks {
                Some((
                    "history_transfer_invalid_block_count",
                    "El total de bloques no coincide con la oferta",
                ))
            } else if payload_bytes.is_empty() {
                Some((
                    "history_transfer_empty_block",
                    "El bloque recibido está vacío",
                ))
            } else if payload_bytes.len() > MAX_HISTORY_BLOCK_BYTES {
                Some((
                    "history_transfer_block_too_large",
                    "El bloque excede el límite de tamaño",
                ))
            } else if !is_lower_history_sha256(&block_hash) {
                Some((
                    "history_transfer_invalid_block_hash",
                    "El hash del bloque tiene un formato inválido",
                ))
            } else if !history_block_hash_matches(&payload_bytes, &block_hash) {
                Some((
                    "history_transfer_block_hash_mismatch",
                    "El hash SHA-256 no coincide con el contenido del bloque",
                ))
            } else if !verify_history_signature(principal, &signature_bytes, &signature) {
                Some((
                    "history_transfer_invalid_block_signature",
                    "La firma Ed25519 del bloque no es válida",
                ))
            } else {
                None
            };
            if let Some((code, message)) = invalid_block {
                send_error(outbound, code, message);
                return Ok(());
            }
            if state
                .history_transfers
                .record_block(
                    transfer_id,
                    snapshot_id,
                    principal.identity_id,
                    principal.device_id,
                    block_index,
                    &block_hash,
                )
                .is_err()
            {
                send_error(
                    outbound,
                    "history_transfer_rejected_block",
                    "Bloque fuera de la transferencia autorizada",
                );
                return Ok(());
            }
            if state.connections.deliver(
                transfer.recipient_identity_id,
                transfer.recipient_device_id,
                &ServerEvent::HistoryTransferBlock {
                    transfer_id,
                    snapshot_id,
                    block_id,
                    operation_id,
                    block_index,
                    total_blocks,
                    block_hash,
                    payload,
                    sender_identity_id: principal.identity_id,
                    sender_device_id: principal.device_id,
                    signature,
                }
                .json(),
            ) == 0
            {
                send_error(
                    outbound,
                    "history_transfer_recipient_offline",
                    "El bloque no pudo entregarse; reanuda la transferencia",
                );
            }
        }
        ClientEvent::HistoryTransferAck {
            transfer_id,
            snapshot_id,
            block_id,
            operation_id,
            block_index,
            block_hash,
            signature,
        } => {
            let Some(transfer) = state.history_transfers.get(transfer_id) else {
                send_error(
                    outbound,
                    "history_transfer_expired",
                    "La transferencia no existe o expiró",
                );
                return Ok(());
            };
            let signature_bytes = ack_signing_bytes(
                transfer_id,
                snapshot_id,
                &block_id,
                block_index,
                &block_hash,
                principal.identity_id,
                principal.device_id,
            );
            if !principal.can_send
                || block_id != format!("{snapshot_id}:{block_index}")
                || operation_id != block_id
                || !verify_history_signature(principal, &signature_bytes, &signature)
            {
                send_error(
                    outbound,
                    "history_transfer_invalid_ack",
                    "ACK de bloque inválido",
                );
                return Ok(());
            }
            if state
                .history_transfers
                .acknowledge_block(
                    transfer_id,
                    snapshot_id,
                    principal.identity_id,
                    principal.device_id,
                    block_index,
                    &block_hash,
                )
                .is_err()
            {
                send_error(
                    outbound,
                    "history_transfer_rejected_ack",
                    "ACK no corresponde al destinatario o bloque",
                );
                return Ok(());
            }
            if state.connections.deliver(
                transfer.sender_identity_id,
                transfer.sender_device_id,
                &ServerEvent::HistoryTransferAck {
                    transfer_id,
                    snapshot_id,
                    block_id,
                    operation_id,
                    block_index,
                    block_hash,
                    recipient_identity_id: principal.identity_id,
                    recipient_device_id: principal.device_id,
                    signature,
                }
                .json(),
            ) == 0
            {
                send_error(
                    outbound,
                    "history_transfer_sender_offline",
                    "ACK almacenado en el dispositivo Web; el emisor puede reanudar",
                );
            }
        }
        ClientEvent::HistoryTransferResume {
            transfer_id,
            snapshot_id,
            received_blocks,
            signature,
        } => {
            let Some(transfer) = state.history_transfers.get(transfer_id) else {
                send_error(
                    outbound,
                    "history_transfer_expired",
                    "La transferencia no existe o expiró",
                );
                return Ok(());
            };
            let signature_bytes = resume_signing_bytes(
                transfer_id,
                snapshot_id,
                &received_blocks,
                principal.identity_id,
                principal.device_id,
            );
            let indexes = received_blocks
                .iter()
                .copied()
                .collect::<std::collections::HashSet<_>>();
            if !principal.can_send
                || snapshot_id != transfer.snapshot_id
                || received_blocks.len() > transfer.total_blocks as usize
                || indexes.len() != received_blocks.len()
                || received_blocks
                    .iter()
                    .any(|index| *index >= transfer.total_blocks)
                || !verify_history_signature(principal, &signature_bytes, &signature)
            {
                send_error(
                    outbound,
                    "history_transfer_invalid_resume",
                    "Solicitud de reanudación inválida",
                );
                return Ok(());
            }
            if state.connections.deliver(
                transfer.sender_identity_id,
                transfer.sender_device_id,
                &ServerEvent::HistoryTransferResume {
                    transfer_id,
                    snapshot_id,
                    received_blocks,
                    recipient_identity_id: principal.identity_id,
                    recipient_device_id: principal.device_id,
                    signature,
                }
                .json(),
            ) == 0
            {
                send_error(
                    outbound,
                    "history_transfer_sender_offline",
                    "El emisor no está conectado",
                );
            }
        }
        ClientEvent::HistoryTransferCancel {
            transfer_id,
            reason,
            signature,
        } => {
            let Some(transfer) = state.history_transfers.get(transfer_id) else {
                send_error(
                    outbound,
                    "history_transfer_expired",
                    "La transferencia no existe o expiró",
                );
                return Ok(());
            };
            let valid_reason = !reason.is_empty()
                && reason.len() <= 64
                && reason
                    .bytes()
                    .all(|byte| byte.is_ascii_lowercase() || byte.is_ascii_digit() || byte == b'_');
            let signed = cancel_signing_bytes(
                transfer_id,
                &reason,
                transfer.sender_identity_id,
                transfer.sender_device_id,
                transfer.recipient_identity_id,
                transfer.recipient_device_id,
            );
            let is_party = (principal.identity_id, principal.device_id)
                == (transfer.sender_identity_id, transfer.sender_device_id)
                || (principal.identity_id, principal.device_id)
                    == (transfer.recipient_identity_id, transfer.recipient_device_id);
            if !principal.can_send
                || !valid_reason
                || !is_party
                || !verify_history_signature(principal, &signed, &signature)
            {
                send_error(
                    outbound,
                    "history_transfer_forbidden",
                    "Cancelación no autorizada",
                );
                return Ok(());
            }
            state.history_transfers.remove(transfer_id);
            let (other_identity, other_device) = if (principal.identity_id, principal.device_id)
                == (transfer.sender_identity_id, transfer.sender_device_id)
            {
                (transfer.recipient_identity_id, transfer.recipient_device_id)
            } else {
                (transfer.sender_identity_id, transfer.sender_device_id)
            };
            state.connections.deliver(
                other_identity,
                other_device,
                &ServerEvent::HistoryTransferCancel {
                    transfer_id,
                    reason,
                    sender_identity_id: transfer.sender_identity_id,
                    sender_device_id: transfer.sender_device_id,
                    recipient_identity_id: transfer.recipient_identity_id,
                    recipient_device_id: transfer.recipient_device_id,
                    signature,
                }
                .json(),
            );
        }
        ClientEvent::HistoryTransferComplete {
            transfer_id,
            snapshot_id,
            snapshot_hash,
            signature,
        } => {
            let Some(transfer) = state.history_transfers.get(transfer_id) else {
                send_error(
                    outbound,
                    "history_transfer_expired",
                    "La transferencia no existe o expiró",
                );
                return Ok(());
            };
            let signed = complete_signing_bytes(
                transfer_id,
                snapshot_id,
                &snapshot_hash,
                principal.identity_id,
                principal.device_id,
            );
            if !principal.can_send
                || snapshot_id != transfer.snapshot_id
                || snapshot_hash != transfer.snapshot_hash
                || !verify_history_signature(principal, &signed, &signature)
                || state.history_transfers.is_complete(transfer_id).is_err()
            {
                send_error(
                    outbound,
                    "history_transfer_invalid_complete",
                    "Finalización inválida o incompleta",
                );
                return Ok(());
            }
            state.history_transfers.remove(transfer_id);
            state.connections.deliver(
                transfer.sender_identity_id,
                transfer.sender_device_id,
                &ServerEvent::HistoryTransferComplete {
                    transfer_id,
                    snapshot_id,
                    snapshot_hash,
                    recipient_identity_id: principal.identity_id,
                    recipient_device_id: principal.device_id,
                    signature,
                }
                .json(),
            );
        }
        ClientEvent::Send {
            message_id,
            operation_id,
            kind: _,
            conversation_id,
            recipient_identity_id,
            recipient_device_id,
            encrypted_payload,
            client_created_at,
            sender_sequence,
        } => {
            let operation_id = operation_id.unwrap_or(message_id);
            if !principal.can_send {
                send_error(outbound, "forbidden", "El token no permite enviar paquetes");
                return Ok(());
            }
            if encrypted_payload.is_empty()
                || encrypted_payload.len() > state.settings.max_message_bytes
            {
                send_ack(
                    outbound,
                    operation_id,
                    message_id,
                    principal.identity_id,
                    principal.device_id,
                    recipient_identity_id,
                    recipient_device_id,
                    "rejected_invalid",
                    None,
                );
                return Ok(());
            }
            let accepted_at = now_millis();
            let pending = PendingMessage {
                message_id,
                operation_id,
                conversation_id: conversation_id.clone(),
                sender_identity_id: principal.identity_id,
                sender_device_id: principal.device_id,
                recipient_identity_id,
                recipient_device_id,
                client_created_at,
                sender_sequence,
                encrypted_payload: encrypted_payload.clone(),
                accepted_at,
            };
            if !state.deduplicator.claim_for_route(
                principal.identity_id,
                operation_id,
                recipient_identity_id,
                recipient_device_id,
            ) {
                let additional_deliveries = fanout_message_to_connected_devices(
                    &state.connections,
                    &state.deduplicator,
                    &state.deliveries,
                    &pending,
                );
                fanout_message_to_sender_devices(
                    &state.connections,
                    &state.deduplicator,
                    &state.deliveries,
                    &pending,
                );
                tracing::info!(
                    event = "MESSAGE_DUPLICATE_ACCEPTED",
                    message_id = %message_id,
                    operation_id = %operation_id
                );
                send_ack(
                    outbound,
                    operation_id,
                    message_id,
                    principal.identity_id,
                    principal.device_id,
                    recipient_identity_id,
                    recipient_device_id,
                    if additional_deliveries > 0 {
                        "accepted_forwarded"
                    } else {
                        "duplicate_accepted"
                    },
                    Some(accepted_at),
                );
                return Ok(());
            }
            let additional_deliveries = fanout_message_to_connected_devices(
                &state.connections,
                &state.deduplicator,
                &state.deliveries,
                &pending,
            );
            fanout_message_to_sender_devices(
                &state.connections,
                &state.deduplicator,
                &state.deliveries,
                &pending,
            );
            tracing::info!(
                event = "MESSAGE_RECEIVED_BY_GATEWAY",
                message_id = %message_id,
                sender_identity_id = %principal.identity_id,
                sender_device_id = %principal.device_id
            );
            let delivery = ServerEvent::Delivery {
                message_id,
                operation_id,
                conversation_id: conversation_id.clone(),
                sender_identity_id: principal.identity_id,
                sender_device_id: principal.device_id,
                recipient_identity_id,
                recipient_device_id,
                encrypted_payload,
                client_created_at,
                sender_sequence,
                accepted_at,
            }
            .json();
            let waiting = state.presence.wait(
                principal.identity_id,
                principal.device_id,
                recipient_identity_id,
                recipient_device_id,
                operation_id,
                outbound.clone(),
            );
            if !state.deliveries.record(
                principal.identity_id,
                principal.device_id,
                recipient_identity_id,
                recipient_device_id,
                operation_id,
            ) {
                state.presence.release(
                    principal.identity_id,
                    principal.device_id,
                    recipient_identity_id,
                    recipient_device_id,
                    operation_id,
                );
                state.deduplicator.release_for_route(
                    principal.identity_id,
                    operation_id,
                    recipient_identity_id,
                    recipient_device_id,
                );
                send_ack(
                    outbound,
                    operation_id,
                    message_id,
                    principal.identity_id,
                    principal.device_id,
                    recipient_identity_id,
                    recipient_device_id,
                    "rejected_invalid",
                    Some(accepted_at),
                );
                return Ok(());
            }
            tracing::info!(
                event = "MESSAGE_VALIDATED",
                message_id = %message_id,
                recipient_identity_id = %recipient_identity_id,
                recipient_device_id = %recipient_device_id
            );
            let delivered =
                state
                    .connections
                    .deliver(recipient_identity_id, recipient_device_id, &delivery);
            if delivered == 0 {
                if !waiting {
                    tracing::warn!(
                        event = "PRESENCE_WAIT_REJECTED",
                        message_id = %message_id,
                        reason = "capacity_reached"
                    );
                }
                state.deliveries.release(
                    principal.identity_id,
                    principal.device_id,
                    recipient_identity_id,
                    recipient_device_id,
                    operation_id,
                );
                state.deduplicator.release_for_route(
                    principal.identity_id,
                    operation_id,
                    recipient_identity_id,
                    recipient_device_id,
                );
                if state.settings.message_persistence_mode == MessagePersistenceMode::None {
                    send_ack(
                        outbound,
                        operation_id,
                        message_id,
                        principal.identity_id,
                        principal.device_id,
                        recipient_identity_id,
                        recipient_device_id,
                        if additional_deliveries > 0 {
                            "accepted_forwarded"
                        } else {
                            "recipient_offline"
                        },
                        Some(accepted_at),
                    );
                } else {
                    match state.delivery_store.accept(pending) {
                        crate::delivery_store::AcceptOutcome::Accepted => {
                            tracing::info!(
                                event = "MESSAGE_QUEUED_RAM",
                                message_id = %message_id,
                                recipient_identity_id = %recipient_identity_id
                            );
                            send_ack(
                                outbound,
                                operation_id,
                                message_id,
                                principal.identity_id,
                                principal.device_id,
                                recipient_identity_id,
                                recipient_device_id,
                                "accepted_queued",
                                Some(accepted_at),
                            );
                            notify_pending(
                                state.clone(),
                                recipient_identity_id,
                                recipient_device_id,
                                message_id,
                                conversation_id.clone(),
                            );
                        }

                        crate::delivery_store::AcceptOutcome::Duplicate => {
                            tracing::info!(
                                event = "MESSAGE_DUPLICATE_ACCEPTED",
                                message_id = %message_id
                            );
                            send_ack(
                                outbound,
                                operation_id,
                                message_id,
                                principal.identity_id,
                                principal.device_id,
                                recipient_identity_id,
                                recipient_device_id,
                                "duplicate_accepted",
                                Some(accepted_at),
                            );
                        }

                        crate::delivery_store::AcceptOutcome::Capacity => {
                            tracing::warn!(
                                event = "MESSAGE_REJECTED_CAPACITY",
                                message_id = %message_id,
                                recipient_identity_id = %recipient_identity_id
                            );
                            send_ack(
                                outbound,
                                operation_id,
                                message_id,
                                principal.identity_id,
                                principal.device_id,
                                recipient_identity_id,
                                recipient_device_id,
                                "rejected_capacity",
                                Some(accepted_at),
                            );
                        }
                    }
                }
                tracing::warn!(
                    event = "MESSAGE_DELIVERY_FAILED",
                    message_id = %message_id,
                    reason = "recipient_offline"
                );
            } else {
                state.presence.release(
                    principal.identity_id,
                    principal.device_id,
                    recipient_identity_id,
                    recipient_device_id,
                    operation_id,
                );
                send_ack(
                    outbound,
                    operation_id,
                    message_id,
                    principal.identity_id,
                    principal.device_id,
                    recipient_identity_id,
                    recipient_device_id,
                    "accepted_forwarded",
                    Some(accepted_at),
                );
                tracing::info!(
                    event = "MESSAGE_FORWARDED",
                    message_id = %message_id,
                    recipient_identity_id = %recipient_identity_id
                );
                tracing::info!(
                    event = "MESSAGE_FORWARDED",
                    message_id = %message_id,
                    recipient_identity_id = %recipient_identity_id,
                    recipient_device_id = %recipient_device_id
                );
            }
        }
        ClientEvent::Acknowledgment {
            message_id,
            operation_id,
            sender_identity_id,
            sender_device_id,
        } => {
            let operation_id = operation_id.unwrap_or(message_id);
            if !state.deliveries.acknowledge(
                sender_identity_id,
                sender_device_id,
                principal.identity_id,
                principal.device_id,
                operation_id,
            ) {
                send_error(
                    outbound,
                    "forbidden",
                    "No existe una entrega pendiente para este paquete",
                );
                return Ok(());
            }
            state.delivery_store.confirm(
                message_id,
                operation_id,
                principal.identity_id,
                principal.device_id,
            );
            tracing::info!(
                event = "MESSAGE_DELIVERED_ACK",
                message_id = %message_id,
                recipient_identity_id = %principal.identity_id
            );
            tracing::info!(
                event = "MESSAGE_ACKNOWLEDGED",
                message_id = %message_id,
                recipient_identity_id = %principal.identity_id,
                recipient_device_id = %principal.device_id
            );
            if sender_identity_id != principal.identity_id {
                let ack = ServerEvent::Acknowledgment {
                    message_id,
                    operation_id,
                    sender_identity_id,
                    sender_device_id,
                    recipient_identity_id: principal.identity_id,
                    recipient_device_id: principal.device_id,
                    status: "delivered",
                    accepted_at: None,
                }
                .json();
                let delivered =
                    state
                        .connections
                        .deliver(sender_identity_id, sender_device_id, &ack);
                if delivered == 0 {
                    send_ack(
                        outbound,
                        operation_id,
                        message_id,
                        sender_identity_id,
                        sender_device_id,
                        principal.identity_id,
                        principal.device_id,
                        "sender_offline",
                        None,
                    );
                }
            }
        }
        ClientEvent::Read {
            message_id,
            operation_id,
            sender_identity_id,
            sender_device_id,
        } => {
            let operation_id = operation_id.unwrap_or(message_id);
            if !state.deliveries.contains(
                sender_identity_id,
                sender_device_id,
                principal.identity_id,
                principal.device_id,
                operation_id,
            ) {
                send_error(
                    outbound,
                    "unknown_delivery",
                    "No existe una entrega pendiente",
                );
                return Ok(());
            }
            let read = ServerEvent::Read {
                message_id,
                operation_id,
                sender_identity_id,
                sender_device_id,
                recipient_identity_id: principal.identity_id,
                recipient_device_id: principal.device_id,
            }
            .json();
            if state
                .connections
                .deliver(sender_identity_id, sender_device_id, &read)
                == 0
            {
                send_error(outbound, "sender_offline", "El remitente no está conectado");
            } else {
                state.deliveries.release(
                    sender_identity_id,
                    sender_device_id,
                    principal.identity_id,
                    principal.device_id,
                    operation_id,
                );
                tracing::info!(
                    event = "MESSAGE_RECEIVED_BY_RECIPIENT",
                    message_id = %message_id
                );
            }
        }
    }
    Ok(())
}

fn handle_file_transfer_offer(
    state: &AppState,
    principal: &Principal,
    metadata: FileTransferMetadata,
    resume: bool,
    outbound: &mpsc::Sender<String>,
) {
    let transfer_id = metadata.transfer_id;
    if !principal.can_send {
        send_transfer_status(outbound, transfer_id, "rejected_forbidden");
        return;
    }
    if !metadata.validate(
        state.settings.max_file_size_bytes,
        state.settings.file_chunk_size_bytes,
    ) {
        send_transfer_status(outbound, transfer_id, "rejected_invalid");
        return;
    }
    if state
        .connections
        .connections_for_device(metadata.recipient_identity_id, metadata.recipient_device_id)
        == 0
    {
        if state.presence.wait_for_device(
            principal.identity_id,
            principal.device_id,
            metadata.recipient_identity_id,
            metadata.recipient_device_id,
            transfer_id,
            outbound.clone(),
        ) {
            send_transfer_status(outbound, transfer_id, "recipient_offline");
        } else {
            send_transfer_status(outbound, transfer_id, "rejected_capacity");
        }
        return;
    }
    match state.file_transfers.register(
        metadata.clone(),
        principal.identity_id,
        principal.device_id,
        state.settings.max_active_file_transfers,
    ) {
        Ok(()) => {}
        Err(TransferError::Capacity) => {
            send_transfer_status(outbound, transfer_id, "rejected_capacity");
            return;
        }
        Err(TransferError::Conflict) => {
            send_transfer_status(outbound, transfer_id, "rejected_conflict");
            return;
        }
        Err(_) => {
            send_transfer_status(outbound, transfer_id, "rejected_invalid");
            return;
        }
    }
    let event = if resume {
        ServerEvent::FileTransferResume {
            transfer_id,
            conversation_id: metadata.conversation_id,
            sender_identity_id: principal.identity_id,
            sender_device_id: principal.device_id,
            recipient_identity_id: metadata.recipient_identity_id,
            recipient_device_id: metadata.recipient_device_id,
            file_name: metadata.file_name,
            mime_type: metadata.mime_type,
            file_size: metadata.file_size,
            total_chunks: metadata.total_chunks,
            chunk_size: metadata.chunk_size,
            file_sha256: metadata.file_sha256,
            client_created_at: metadata.client_created_at,
        }
    } else {
        ServerEvent::FileTransferOffer {
            transfer_id,
            conversation_id: metadata.conversation_id,
            sender_identity_id: principal.identity_id,
            sender_device_id: principal.device_id,
            recipient_identity_id: metadata.recipient_identity_id,
            recipient_device_id: metadata.recipient_device_id,
            file_name: metadata.file_name,
            mime_type: metadata.mime_type,
            file_size: metadata.file_size,
            total_chunks: metadata.total_chunks,
            chunk_size: metadata.chunk_size,
            file_sha256: metadata.file_sha256,
            client_created_at: metadata.client_created_at,
        }
    }
    .json();
    if state.connections.deliver(
        metadata.recipient_identity_id,
        metadata.recipient_device_id,
        &event,
    ) == 0
    {
        send_transfer_status(outbound, transfer_id, "rejected_backpressure");
    } else {
        send_transfer_status(outbound, transfer_id, "offered");
    }
}

fn handle_binary_frame(
    state: &AppState,
    principal: &Principal,
    frame: &[u8],
    outbound: &mpsc::Sender<String>,
) {
    let chunk = match BinaryChunk::parse(frame) {
        Ok(chunk) => chunk,
        Err(_) => {
            send_error(outbound, "invalid_binary_frame", "Invalid file chunk frame");
            return;
        }
    };
    let transfer_id = chunk.transfer_id;
    if !principal.can_send {
        send_transfer_status(outbound, transfer_id, "rejected_forbidden");
        return;
    }
    let Some(active) = state.file_transfers.get(transfer_id) else {
        send_transfer_status(outbound, transfer_id, "rejected_unknown_transfer");
        return;
    };
    if active.sender_identity_id != principal.identity_id
        || active.sender_device_id != principal.device_id
    {
        send_transfer_status(outbound, transfer_id, "rejected_forbidden");
        return;
    }
    if !chunk.validate(&active.metadata) {
        send_transfer_status(outbound, transfer_id, "rejected_invalid");
        return;
    }
    let Some((receiver_identity_id, receiver_device_id)) = active.accepted_receiver else {
        send_transfer_status(outbound, transfer_id, "rejected_not_accepted");
        return;
    };
    if state
        .connections
        .connections_for_device(receiver_identity_id, receiver_device_id)
        == 0
    {
        if state.presence.wait_for_device(
            principal.identity_id,
            principal.device_id,
            receiver_identity_id,
            receiver_device_id,
            transfer_id,
            outbound.clone(),
        ) {
            send_transfer_status(outbound, transfer_id, "recipient_offline");
        } else {
            send_transfer_status(outbound, transfer_id, "rejected_capacity");
        }
        return;
    }
    let newly_reserved = match state.file_transfers.reserve_chunk(
        transfer_id,
        principal.identity_id,
        principal.device_id,
        chunk.chunk_index,
        &raw_sha256_hex(chunk.sha256),
    ) {
        Ok(newly_reserved) => newly_reserved,
        Err(error) => {
            send_transfer_status(outbound, transfer_id, transfer_error_code(error));
            return;
        }
    };
    if state
        .connections
        .deliver_binary(receiver_identity_id, receiver_device_id, frame)
        == 0
    {
        if newly_reserved {
            state.file_transfers.release_chunk(
                transfer_id,
                principal.identity_id,
                principal.device_id,
                chunk.chunk_index,
            );
        }
        send_transfer_status(outbound, transfer_id, "rejected_backpressure");
    }
}

fn transfer_error_code(error: TransferError) -> &'static str {
    match error {
        TransferError::InvalidMetadata | TransferError::InvalidChunk => "rejected_invalid",
        TransferError::Capacity => "rejected_capacity",
        TransferError::Conflict => "rejected_conflict",
        TransferError::Unknown => "rejected_unknown_transfer",
        TransferError::Unauthorized => "rejected_forbidden",
        TransferError::WindowFull => "rejected_window_full",
    }
}

fn send_transfer_status(outbound: &mpsc::Sender<String>, transfer_id: Uuid, status: &'static str) {
    let _ = outbound.try_send(
        ServerEvent::FileTransferStatus {
            transfer_id,
            status,
        }
        .json(),
    );
}

fn send_transfer_error(outbound: &mpsc::Sender<String>, transfer_id: Uuid, code: &'static str) {
    let _ = outbound.try_send(
        ServerEvent::FileTransferError {
            transfer_id,
            code: code.to_owned(),
            message: transfer_status_message(code).to_owned(),
        }
        .json(),
    );
}

fn transfer_status_message(code: &str) -> &'static str {
    match code {
        "rejected_capacity" => "Too many active file transfers",
        "rejected_conflict" => "Transfer ID conflicts with existing metadata",
        "rejected_unknown_transfer" => "Unknown or expired file transfer",
        "rejected_forbidden" => "File transfer action is not authorized",
        "rejected_not_accepted" => "The recipient has not accepted this transfer",
        "rejected_backpressure" => "Recipient outbound channel is full",
        "rejected_window_full" => "Four file chunks are already in flight",
        "rejected_incomplete" => "Not all file chunks have been acknowledged",
        "rejected_chunks_in_flight" => "File chunks are still awaiting acknowledgment",
        "recipient_offline" => "Recipient is not connected",
        "rejected_invalid" => "Invalid file transfer data",
        _ => "File transfer failed",
    }
}

fn is_within_message_delete_window(client_created_at: u64, now: u64) -> bool {
    client_created_at <= now && now - client_created_at <= MESSAGE_DELETE_WINDOW_MILLIS
}

fn notify_pending(
    state: AppState,
    recipient_identity_id: Uuid,
    recipient_device_id: Uuid,
    message_id: Uuid,
    conversation_id: Option<String>,
) {
    let Some(token) = state.settings.admin_token.clone() else {
        return;
    };
    let base_url = state.settings.notification_base_url.trim_end_matches('/');
    let url = format!("{base_url}/api/internal/realtime/message-pending");
    tokio::spawn(async move {
        let response = state
            .notification_client
            .post(url)
            .bearer_auth(token)
            .json(&serde_json::json!({
                "identityId": recipient_identity_id,
                "deviceId": recipient_device_id,
                "messageId": message_id,
                "conversationId": conversation_id
            }))
            .send()
            .await;
        match response {
            Ok(response) if response.status().is_success() => {
                tracing::info!(
                    event = "PUSH_NOTIFICATION_DISPATCHED",
                    message_id = %message_id,
                    recipient_identity_id = %recipient_identity_id
                );
            }
            Ok(response) => {
                tracing::warn!(
                    event = "PUSH_NOTIFICATION_REJECTED",
                    message_id = %message_id,
                    status = response.status().as_u16()
                );
            }
            Err(error) => {
                tracing::warn!(
                    event = "PUSH_NOTIFICATION_UNAVAILABLE",
                    message_id = %message_id,
                    error = %error
                );
            }
        }
    });
}

fn send_ack(
    outbound: &mpsc::Sender<String>,
    operation_id: Uuid,
    message_id: Uuid,
    sender_identity_id: Uuid,
    sender_device_id: Uuid,
    recipient_identity_id: Uuid,
    recipient_device_id: Uuid,
    status: &'static str,
    accepted_at: Option<u64>,
) {
    let _ = outbound.try_send(
        ServerEvent::Acknowledgment {
            message_id,
            operation_id,
            sender_identity_id,
            sender_device_id,
            recipient_identity_id,
            recipient_device_id,
            status,
            accepted_at,
        }
        .json(),
    );
}

fn fanout_message_to_connected_devices(
    connections: &ConnectionManager,
    deduplicator: &Deduplicator,
    deliveries: &DeliveryTracker,
    message: &PendingMessage,
) -> usize {
    let mut delivered = 0;
    for recipient_device_id in connections.device_ids_for_identity(message.recipient_identity_id) {
        if recipient_device_id == message.recipient_device_id
            || (message.sender_identity_id == message.recipient_identity_id
                && recipient_device_id == message.sender_device_id)
        {
            continue;
        }
        if !deduplicator.claim_for_route(
            message.sender_identity_id,
            message.operation_id,
            message.recipient_identity_id,
            recipient_device_id,
        ) {
            continue;
        }
        if !deliveries.record(
            message.sender_identity_id,
            message.sender_device_id,
            message.recipient_identity_id,
            recipient_device_id,
            message.operation_id,
        ) {
            deduplicator.release_for_route(
                message.sender_identity_id,
                message.operation_id,
                message.recipient_identity_id,
                recipient_device_id,
            );
            continue;
        }

        let mut device_message = message.clone();
        device_message.recipient_device_id = recipient_device_id;
        let event = pending_delivery_event(&device_message);
        let device_delivered =
            connections.deliver(message.recipient_identity_id, recipient_device_id, &event);
        if device_delivered == 0 {
            deliveries.release(
                message.sender_identity_id,
                message.sender_device_id,
                message.recipient_identity_id,
                recipient_device_id,
                message.operation_id,
            );
            deduplicator.release_for_route(
                message.sender_identity_id,
                message.operation_id,
                message.recipient_identity_id,
                recipient_device_id,
            );
            continue;
        }
        delivered += device_delivered;
        tracing::info!(
            event = "MESSAGE_FANOUT_FORWARDED",
            message_id = %message.message_id,
            recipient_identity_id = %message.recipient_identity_id,
            recipient_device_id = %recipient_device_id
        );
    }
    delivered
}

fn fanout_message_to_sender_devices(
    connections: &ConnectionManager,
    deduplicator: &Deduplicator,
    deliveries: &DeliveryTracker,
    message: &PendingMessage,
) -> usize {
    if message.sender_identity_id == message.recipient_identity_id {
        return 0;
    }

    let mut sender_copy = message.clone();
    sender_copy.recipient_identity_id = message.sender_identity_id;
    sender_copy.recipient_device_id = message.sender_device_id;
    fanout_message_to_connected_devices(connections, deduplicator, deliveries, &sender_copy)
}

fn pending_delivery_event(message: &PendingMessage) -> String {
    ServerEvent::Delivery {
        message_id: message.message_id,
        operation_id: message.operation_id,
        conversation_id: message.conversation_id.clone(),
        sender_identity_id: message.sender_identity_id,
        sender_device_id: message.sender_device_id,
        recipient_identity_id: message.recipient_identity_id,
        recipient_device_id: message.recipient_device_id,
        encrypted_payload: message.encrypted_payload.clone(),
        client_created_at: message.client_created_at,
        sender_sequence: message.sender_sequence,
        accepted_at: message.accepted_at,
    }
    .json()
}

fn persistence_mode_name(mode: MessagePersistenceMode) -> &'static str {
    match mode {
        MessagePersistenceMode::None => "NONE",
        MessagePersistenceMode::Ram => "RAM",
    }
}

fn verify_history_signature(principal: &Principal, message: &[u8], signature: &str) -> bool {
    let Ok(signature) = URL_SAFE_NO_PAD.decode(signature) else {
        return false;
    };
    signature.len() == 64 && principal.verify_device_signature(message, &signature)
}

fn send_error(outbound: &mpsc::Sender<String>, code: &'static str, message: &'static str) {
    let _ = outbound.try_send(ServerEvent::Error { code, message }.json());
}

fn valid_profile_identity_ref(value: &str) -> bool {
    value
        .strip_prefix("jchat:identity:v1:ed25519-sha256:")
        .is_some_and(|fingerprint| {
            fingerprint.len() == 43
                && fingerprint
                    .bytes()
                    .all(|byte| byte.is_ascii_alphanumeric() || byte == b'_' || byte == b'-')
        })
}

fn valid_public_username(value: &str) -> bool {
    (3..=50).contains(&value.len())
        && value
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || byte == b'_')
}

fn valid_profile_hash(value: &str) -> bool {
    value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}

fn history_block_hash_matches(payload: &[u8], expected_hash: &str) -> bool {
    sha256_hex(payload) == expected_hash
}

#[cfg(test)]
mod tests {
    use super::{
        AuthorizationOutcome, CallTargetResponse, IncomingCallPushRequest,
        MESSAGE_DELETE_WINDOW_MILLIS, RealtimeAuthorizationRequest, RealtimeAuthorizationResponse,
        admin_error, bearer_token, classify_authorization_response,
        fanout_message_to_connected_devices, fanout_message_to_sender_devices,
        has_valid_admin_bearer, history_block_hash_matches, is_within_message_delete_window,
    };
    use crate::{
        connection::{ConnectionInfo, ConnectionManager, Deduplicator, DeliveryTracker},
        delivery_store::PendingMessage,
    };
    use axum::{
        body::to_bytes,
        http::{HeaderMap, HeaderValue, StatusCode, header},
    };
    use tokio::sync::mpsc;
    use uuid::Uuid;

    fn register_test_device(
        connections: &ConnectionManager,
        identity_id: Uuid,
        device_id: Uuid,
    ) -> mpsc::Receiver<String> {
        let (sender, receiver) = mpsc::channel(8);
        assert!(connections.register(
            ConnectionInfo {
                connection_id: Uuid::new_v4(),
                user_id: None,
                username: None,
                identity_id,
                identity_ref: None,
                device_id,
                device_name: None,
                session_id: None,
                jti: None,
                platform: None,
                connected_at: 1,
                last_activity_at: 1,
                state: "CONNECTED",
            },
            sender,
            3,
        ));
        receiver
    }

    #[test]
    fn incoming_call_push_contract_contains_only_call_routing_metadata() {
        let call_id = Uuid::new_v4();
        let request = IncomingCallPushRequest {
            call_id,
            recipient_identity_id: Uuid::new_v4(),
            recipient_device_id: Uuid::new_v4(),
            sender_identity_id: Uuid::new_v4(),
            sender_device_id: Uuid::new_v4(),
            call_type: "VOICE",
            created_at: 1_700_000_000_000,
            expires_at: 1_700_000_030_000,
        };
        let value = serde_json::to_value(request).expect("serializable push request");
        let object = value.as_object().expect("push request object");
        assert_eq!(object.len(), 8);
        assert_eq!(value["callId"], call_id.to_string());
        assert_eq!(value["callType"], "VOICE");
        assert_eq!(value["createdAt"], 1_700_000_000_000u64);
        assert_eq!(value["expiresAt"], 1_700_000_030_000u64);
        assert!(value.get("payload").is_none());
        assert!(value.get("sdp").is_none());
        assert!(value.get("ice").is_none());
    }

    #[test]
    fn call_target_response_accepts_backend_camel_case() {
        let device_id = Uuid::new_v4();
        let response: CallTargetResponse = serde_json::from_value(serde_json::json!({
            "deviceIds": [device_id]
        }))
        .expect("backend target response");
        assert_eq!(response.device_ids, vec![device_id]);
    }

    #[test]
    fn incoming_message_fanout_targets_other_connected_devices_and_deduplicates() {
        let connections = ConnectionManager::default();
        let deduplicator = Deduplicator::default();
        let deliveries = DeliveryTracker::default();
        let sender_identity_id = Uuid::new_v4();
        let sender_device_id = Uuid::new_v4();
        let recipient_identity_id = Uuid::new_v4();
        let primary_device_id = Uuid::new_v4();
        let secondary_device_id = Uuid::new_v4();
        let _primary = register_test_device(&connections, recipient_identity_id, primary_device_id);
        let mut secondary =
            register_test_device(&connections, recipient_identity_id, secondary_device_id);
        let message = PendingMessage {
            message_id: Uuid::new_v4(),
            operation_id: Uuid::new_v4(),
            conversation_id: Some("direct:peer".to_owned()),
            sender_identity_id,
            sender_device_id,
            recipient_identity_id,
            recipient_device_id: primary_device_id,
            client_created_at: Some(123),
            sender_sequence: Some(7),
            encrypted_payload: "payload".to_owned(),
            accepted_at: 456,
        };

        assert_eq!(
            fanout_message_to_connected_devices(&connections, &deduplicator, &deliveries, &message,),
            1
        );
        let delivery: serde_json::Value =
            serde_json::from_str(&secondary.try_recv().expect("secondary device delivery"))
                .expect("valid delivery event");
        assert_eq!(delivery["type"], "delivery");
        assert_eq!(
            delivery["recipient_device_id"],
            secondary_device_id.to_string()
        );
        assert_eq!(
            delivery["sender_identity_id"],
            sender_identity_id.to_string()
        );
        assert_eq!(
            fanout_message_to_connected_devices(&connections, &deduplicator, &deliveries, &message,),
            0
        );
        assert!(secondary.try_recv().is_err());
        assert!(deliveries.acknowledge(
            sender_identity_id,
            sender_device_id,
            recipient_identity_id,
            secondary_device_id,
            message.operation_id,
        ));
    }

    #[test]
    fn outgoing_message_fanout_syncs_to_other_sender_devices() {
        let connections = ConnectionManager::default();
        let deduplicator = Deduplicator::default();
        let deliveries = DeliveryTracker::default();
        let sender_identity_id = Uuid::new_v4();
        let sender_device_id = Uuid::new_v4();
        let sender_web_device_id = Uuid::new_v4();
        let recipient_identity_id = Uuid::new_v4();
        let recipient_device_id = Uuid::new_v4();
        let mut sender = register_test_device(&connections, sender_identity_id, sender_device_id);
        let mut sender_web =
            register_test_device(&connections, sender_identity_id, sender_web_device_id);
        let mut recipient =
            register_test_device(&connections, recipient_identity_id, recipient_device_id);
        let message = PendingMessage {
            message_id: Uuid::new_v4(),
            operation_id: Uuid::new_v4(),
            conversation_id: Some("direct:peer".to_owned()),
            sender_identity_id,
            sender_device_id,
            recipient_identity_id,
            recipient_device_id,
            client_created_at: Some(123),
            sender_sequence: Some(7),
            encrypted_payload: "payload".to_owned(),
            accepted_at: 456,
        };

        assert_eq!(
            fanout_message_to_sender_devices(&connections, &deduplicator, &deliveries, &message,),
            1
        );
        assert!(sender.try_recv().is_err());
        assert!(recipient.try_recv().is_err());

        let delivery: serde_json::Value =
            serde_json::from_str(&sender_web.try_recv().expect("sender device delivery"))
                .expect("valid delivery event");
        assert_eq!(delivery["type"], "delivery");
        assert_eq!(
            delivery["sender_identity_id"],
            sender_identity_id.to_string()
        );
        assert_eq!(delivery["sender_device_id"], sender_device_id.to_string());
        assert_eq!(
            delivery["recipient_identity_id"],
            sender_identity_id.to_string()
        );
        assert_eq!(
            delivery["recipient_device_id"],
            sender_web_device_id.to_string()
        );
        assert_eq!(delivery["message_id"], message.message_id.to_string());
        assert_eq!(delivery["operation_id"], message.operation_id.to_string());
        assert_eq!(
            fanout_message_to_sender_devices(&connections, &deduplicator, &deliveries, &message,),
            0
        );
        assert!(deliveries.acknowledge(
            sender_identity_id,
            sender_device_id,
            sender_identity_id,
            sender_web_device_id,
            message.operation_id,
        ));
    }

    #[test]
    fn self_sync_fanout_does_not_echo_to_the_sending_device() {
        let connections = ConnectionManager::default();
        let identity_id = Uuid::new_v4();
        let sender_device_id = Uuid::new_v4();
        let primary_device_id = Uuid::new_v4();
        let secondary_device_id = Uuid::new_v4();
        let mut sender = register_test_device(&connections, identity_id, sender_device_id);
        let _primary = register_test_device(&connections, identity_id, primary_device_id);
        let mut secondary = register_test_device(&connections, identity_id, secondary_device_id);
        let message = PendingMessage {
            message_id: Uuid::new_v4(),
            operation_id: Uuid::new_v4(),
            conversation_id: Some("direct:peer".to_owned()),
            sender_identity_id: identity_id,
            sender_device_id,
            recipient_identity_id: identity_id,
            recipient_device_id: primary_device_id,
            client_created_at: Some(123),
            sender_sequence: Some(7),
            encrypted_payload: "payload".to_owned(),
            accepted_at: 456,
        };

        assert_eq!(
            fanout_message_to_connected_devices(
                &connections,
                &Deduplicator::default(),
                &DeliveryTracker::default(),
                &message,
            ),
            1
        );
        assert!(sender.try_recv().is_err());
        let delivery: serde_json::Value =
            serde_json::from_str(&secondary.try_recv().expect("secondary device delivery"))
                .expect("valid delivery event");
        assert_eq!(
            delivery["recipient_device_id"],
            secondary_device_id.to_string()
        );
    }

    #[test]
    fn history_blocks_are_validated_against_the_sha256_digest_of_the_payload() {
        let payload = "snapshot con acentos: conversación".as_bytes();
        let expected_hash = crate::file_transfer::sha256_hex(payload);

        assert!(history_block_hash_matches(payload, &expected_hash));
        assert!(!history_block_hash_matches(
            payload,
            &crate::file_transfer::raw_sha256_hex(payload),
        ));
    }

    #[tokio::test]
    async fn admin_auth_errors_include_a_copyable_json_reason() {
        let response = admin_error(StatusCode::UNAUTHORIZED, "invalid_admin_token");
        assert_eq!(response.status(), StatusCode::UNAUTHORIZED);
        let body = to_bytes(response.into_body(), 1024)
            .await
            .expect("admin error body");
        assert_eq!(body.as_ref(), br#"{"error":"invalid_admin_token"}"#);
    }

    #[test]
    fn authorization_request_contains_only_authenticated_principal_ids() {
        let request = RealtimeAuthorizationRequest {
            identity_id: Uuid::from_u128(1),
            device_id: Uuid::from_u128(2),
            session_id: Some("session-1".to_owned()),
            device_signing_public_key: Some("A".repeat(43)),
        };
        let value = serde_json::to_value(request).expect("serialize authorization request");
        assert_eq!(value["identity_id"], "00000000-0000-0000-0000-000000000001");
        assert_eq!(value["device_id"], "00000000-0000-0000-0000-000000000002");
        assert_eq!(value["session_id"], "session-1");
    }

    #[test]
    fn confirmed_device_and_session_revocations_are_distinct() {
        for reason in ["device_revoked", "session_revoked", "identity_revoked"] {
            let body = RealtimeAuthorizationResponse {
                authorized: false,
                reason: Some(reason.to_owned()),
            };
            assert_eq!(
                classify_authorization_response(403, Some(&body)),
                AuthorizationOutcome::Revoked,
            );
        }
    }

    #[test]
    fn missing_and_forbidden_authorizations_do_not_create_revocation() {
        let missing = RealtimeAuthorizationResponse {
            authorized: false,
            reason: Some("device_not_found".to_owned()),
        };
        assert_eq!(
            classify_authorization_response(404, Some(&missing)),
            AuthorizationOutcome::Missing,
        );

        let forbidden = RealtimeAuthorizationResponse {
            authorized: false,
            reason: Some("device_identity_mismatch".to_owned()),
        };
        assert_eq!(
            classify_authorization_response(403, Some(&forbidden)),
            AuthorizationOutcome::Forbidden,
        );
    }

    #[test]
    fn network_http_and_timeout_failures_are_temporary() {
        for status_code in [408, 429, 500, 502, 503, 504] {
            assert_eq!(
                classify_authorization_response(status_code, None),
                AuthorizationOutcome::Temporary,
            );
        }
    }

    #[test]
    fn valid_authorization_is_distinct_from_temporary_failure() {
        let valid = RealtimeAuthorizationResponse {
            authorized: true,
            reason: Some("authorized".to_owned()),
        };
        assert_eq!(
            classify_authorization_response(200, Some(&valid)),
            AuthorizationOutcome::Authorized,
        );
        assert_eq!(
            classify_authorization_response(200, None),
            AuthorizationOutcome::Temporary,
        );
    }

    #[test]
    fn reads_bearer_header_and_browser_subprotocol_without_echoing_token() {
        let mut headers = HeaderMap::new();
        headers.insert(
            header::AUTHORIZATION,
            HeaderValue::from_static("Bearer abc.def"),
        );
        assert_eq!(bearer_token(&headers).as_deref(), Some("abc.def"));

        headers.remove(header::AUTHORIZATION);
        headers.insert(
            "sec-websocket-protocol",
            HeaderValue::from_static("jchat.v1, jchat.auth.abc.def"),
        );
        assert_eq!(bearer_token(&headers).as_deref(), Some("abc.def"));
    }

    #[test]
    fn admin_routes_require_the_configured_bearer_secret() {
        let secret = "a".repeat(32);
        let mut headers = HeaderMap::new();
        assert!(!has_valid_admin_bearer(&headers, &secret));

        headers.insert(
            header::AUTHORIZATION,
            HeaderValue::from_str(&format!("Bearer {secret}")).expect("valid header"),
        );
        assert!(has_valid_admin_bearer(&headers, &secret));

        headers.insert(
            header::AUTHORIZATION,
            HeaderValue::from_static("Bearer incorrect-secret"),
        );
        assert!(!has_valid_admin_bearer(&headers, &secret));
    }

    #[test]
    fn message_deletion_is_limited_to_sixty_hours_and_rejects_future_timestamps() {
        let now = MESSAGE_DELETE_WINDOW_MILLIS + 100;
        assert!(is_within_message_delete_window(100, now));
        assert!(!is_within_message_delete_window(99, now));
        assert!(!is_within_message_delete_window(now + 1, now));
    }
}
