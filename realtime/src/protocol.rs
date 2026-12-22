use crate::profile::{ProfileAvatarManifest, ProfileAvatarPolicy};
use serde::{Deserialize, Serialize};
use uuid::Uuid;

#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct ContactNameEntry {
    pub contact_identity_id: Uuid,
    #[serde(default)]
    pub contact_identity_ref: Option<String>,
    pub local_name: Option<String>,
}

pub const CALL_PROTOCOL_VERSION: u16 = 1;
pub const CALL_MAX_PAYLOAD_BYTES: usize = 64 * 1024;

#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum CallKind {
    Voice,
    Video,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct CallClientEnvelope {
    pub protocol_version: u16,
    pub call_id: Uuid,
    pub event_id: Uuid,
    pub recipient_identity_id: Uuid,
    #[serde(default)]
    pub recipient_device_id: Option<Uuid>,
    pub kind: CallKind,
    pub created_at: u64,
    pub expires_at: u64,
}

#[derive(Clone, Debug, Serialize)]
pub struct CallServerEnvelope {
    pub protocol_version: u16,
    pub call_id: Uuid,
    pub event_id: Uuid,
    pub sender_identity_id: Uuid,
    pub sender_device_id: Uuid,
    pub recipient_identity_id: Uuid,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub recipient_device_id: Option<Uuid>,
    pub kind: CallKind,
    pub created_at: u64,
    pub expires_at: u64,
}

#[derive(Debug, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum ClientEvent {
    Send {
        message_id: Uuid,
        #[serde(default)]
        operation_id: Option<Uuid>,
        #[serde(default)]
        kind: Option<String>,
        #[serde(default)]
        conversation_id: Option<String>,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
        encrypted_payload: String,
        #[serde(default)]
        client_created_at: Option<u64>,
        #[serde(default)]
        sender_sequence: Option<u64>,
    },
    Acknowledgment {
        message_id: Uuid,
        #[serde(default)]
        operation_id: Option<Uuid>,
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
    },
    Read {
        message_id: Uuid,
        #[serde(default)]
        operation_id: Option<Uuid>,
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
    },
    DeleteMessage {
        message_id: Uuid,
        conversation_id: String,
        recipient_identity_id: Uuid,
        client_created_at: u64,
    },
    ConfirmMessageDeletion {
        message_id: Uuid,
        sender_identity_id: Uuid,
        client_created_at: u64,
        deleted_at: u64,
        status: String,
        #[serde(default)]
        diagnostic: Option<String>,
    },
    ProfileAvatarPolicyUpdate {
        policy: ProfileAvatarPolicy,
        signature: String,
    },
    ProfileNamePublish {
        username: String,
        recipient_identity_refs: Vec<String>,
    },
    ContactNamesSyncRequest {
        request_id: Uuid,
    },
    ContactNamesSyncState {
        request_id: Uuid,
        contacts: Vec<ContactNameEntry>,
    },
    ProfileAvatarPublish {
        manifest: ProfileAvatarManifest,
        signature: String,
    },
    ProfileAvatarSyncRequest {
        request_id: Uuid,
        owner_identity_ref: String,
        known_version: u64,
        known_manifest_hash: String,
    },
    ProfileAvatarState {
        request_id: Uuid,
        manifest: ProfileAvatarManifest,
        signature: String,
        #[serde(default)]
        image_bytes: Option<String>,
    },
    FileTransferStart {
        transfer_id: Uuid,
        conversation_id: String,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
        file_name: String,
        mime_type: String,
        file_size: u64,
        total_chunks: u32,
        chunk_size: u32,
        file_sha256: String,
        #[serde(default)]
        client_created_at: i64,
    },
    FileTransferResume {
        transfer_id: Uuid,
        conversation_id: String,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
        file_name: String,
        mime_type: String,
        file_size: u64,
        total_chunks: u32,
        chunk_size: u32,
        file_sha256: String,
        #[serde(default)]
        client_created_at: i64,
    },
    FileTransferAccept {
        transfer_id: Uuid,
        sender_identity_id: Uuid,
        received_chunks: Vec<u32>,
    },
    FileChunkAck {
        transfer_id: Uuid,
        chunk_index: u32,
        chunk_sha256: String,
    },
    FileTransferComplete {
        transfer_id: Uuid,
        file_sha256: String,
    },
    FileTransferCancel {
        transfer_id: Uuid,
    },
    FileTransferError {
        transfer_id: Uuid,
        code: String,
        message: String,
    },
    HistoryTransferRequest {
        transfer_id: Uuid,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
        signature: String,
    },
    HistoryTransferStart {
        transfer_id: Uuid,
        snapshot_id: Uuid,
        snapshot_cutoff_cursor: String,
        total_blocks: u32,
        snapshot_hash: String,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
        signature: String,
    },
    HistoryTransferBlock {
        transfer_id: Uuid,
        snapshot_id: Uuid,
        block_id: String,
        operation_id: String,
        block_index: u32,
        total_blocks: u32,
        block_hash: String,
        payload: String,
        signature: String,
    },
    HistoryTransferAck {
        transfer_id: Uuid,
        snapshot_id: Uuid,
        block_id: String,
        operation_id: String,
        block_index: u32,
        block_hash: String,
        signature: String,
    },
    HistoryTransferResume {
        transfer_id: Uuid,
        snapshot_id: Uuid,
        received_blocks: Vec<u32>,
        signature: String,
    },
    HistoryTransferCancel {
        transfer_id: Uuid,
        reason: String,
        signature: String,
    },
    HistoryTransferComplete {
        transfer_id: Uuid,
        snapshot_id: Uuid,
        snapshot_hash: String,
        signature: String,
    },
    CallInvite {
        #[serde(flatten)]
        envelope: CallClientEnvelope,
        #[serde(default)]
        payload: Option<serde_json::Value>,
    },
    CallRinging {
        #[serde(flatten)]
        envelope: CallClientEnvelope,
        #[serde(default)]
        payload: Option<serde_json::Value>,
    },
    CallAccept {
        #[serde(flatten)]
        envelope: CallClientEnvelope,
        #[serde(default)]
        payload: Option<serde_json::Value>,
    },
    CallReject {
        #[serde(flatten)]
        envelope: CallClientEnvelope,
        #[serde(default)]
        payload: Option<serde_json::Value>,
    },
    CallBusy {
        #[serde(flatten)]
        envelope: CallClientEnvelope,
        #[serde(default)]
        payload: Option<serde_json::Value>,
    },
    CallOffer {
        #[serde(flatten)]
        envelope: CallClientEnvelope,
        #[serde(default)]
        payload: Option<serde_json::Value>,
    },
    CallAnswer {
        #[serde(flatten)]
        envelope: CallClientEnvelope,
        #[serde(default)]
        payload: Option<serde_json::Value>,
    },
    IceCandidate {
        #[serde(flatten)]
        envelope: CallClientEnvelope,
        #[serde(default)]
        payload: Option<serde_json::Value>,
    },
    CallEnd {
        #[serde(flatten)]
        envelope: CallClientEnvelope,
        #[serde(default)]
        payload: Option<serde_json::Value>,
    },
    CallCancel {
        #[serde(flatten)]
        envelope: CallClientEnvelope,
        #[serde(default)]
        payload: Option<serde_json::Value>,
    },
    CallTerminationAck {
        #[serde(flatten)]
        envelope: CallClientEnvelope,
    },
    CallTimeout {
        #[serde(flatten)]
        envelope: CallClientEnvelope,
        #[serde(default)]
        payload: Option<serde_json::Value>,
    },
    CallHeartbeat {
        #[serde(flatten)]
        envelope: CallClientEnvelope,
    },
    CallConnected {
        #[serde(flatten)]
        envelope: CallClientEnvelope,
    },
}

#[derive(Debug, Serialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum ServerEvent {
    Connected {
        connection_id: Uuid,
        identity_id: Uuid,
        device_id: Uuid,
    },
    DeviceRevoked {
        identity_id: Uuid,
        device_id: Uuid,
    },
    Delivery {
        message_id: Uuid,
        operation_id: Uuid,
        #[serde(skip_serializing_if = "Option::is_none")]
        conversation_id: Option<String>,
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
        encrypted_payload: String,
        #[serde(skip_serializing_if = "Option::is_none")]
        client_created_at: Option<u64>,
        #[serde(skip_serializing_if = "Option::is_none")]
        sender_sequence: Option<u64>,
        accepted_at: u64,
    },
    Acknowledgment {
        message_id: Uuid,
        operation_id: Uuid,
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
        status: &'static str,
        accepted_at: Option<u64>,
    },
    Read {
        message_id: Uuid,
        operation_id: Uuid,
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
    },
    MessageDeleted {
        message_id: Uuid,
        conversation_id: String,
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
        recipient_identity_id: Uuid,
        client_created_at: u64,
        deleted_at: u64,
    },
    MessageDeletionAck {
        message_id: Uuid,
        status: &'static str,
    },
    MessageDeletionConfirmation {
        message_id: Uuid,
        sender_identity_id: Uuid,
        recipient_identity_id: Uuid,
        client_created_at: u64,
        deleted_at: u64,
        status: String,
        #[serde(skip_serializing_if = "Option::is_none")]
        diagnostic: Option<String>,
    },
    RecipientOnline {
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
    },
    ProfileAvatarPolicyUpdate {
        owner_identity_id: Uuid,
        owner_user_id: Option<String>,
        policy: ProfileAvatarPolicy,
        signature: String,
    },
    ProfileNameUpdated {
        owner_identity_id: Uuid,
        owner_user_id: String,
        owner_identity_ref: String,
        username: String,
        updated_at: u64,
    },
    ProfileNameUpdateResult {
        status: &'static str,
        queued_recipients: usize,
    },
    ContactNamesSyncRequest {
        request_id: Uuid,
        requester_identity_id: Uuid,
        requester_device_id: Uuid,
    },
    ContactNamesSyncState {
        request_id: Uuid,
        owner_identity_id: Uuid,
        contacts: Vec<ContactNameEntry>,
    },
    ProfileAvatarPolicyResult {
        status: &'static str,
    },
    ProfileAvatarUpdated {
        owner_identity_id: Uuid,
        owner_user_id: Option<String>,
        manifest: ProfileAvatarManifest,
        signature: String,
        policy: ProfileAvatarPolicy,
        policy_signature: String,
    },
    ProfileAvatarResult {
        request_id: Uuid,
        status: &'static str,
    },
    ProfileAvatarSyncRequest {
        request_id: Uuid,
        requester_identity_ref: String,
        requester_identity_id: Uuid,
        requester_device_id: Uuid,
        known_version: u64,
        known_manifest_hash: String,
    },
    ProfileAvatarSyncStatus {
        request_id: Uuid,
        status: &'static str,
    },
    ProfileAvatarState {
        request_id: Uuid,
        owner_identity_id: Uuid,
        owner_user_id: Option<String>,
        manifest: ProfileAvatarManifest,
        signature: String,
        policy: ProfileAvatarPolicy,
        policy_signature: String,
        #[serde(skip_serializing_if = "Option::is_none")]
        image_bytes: Option<String>,
    },
    Error {
        code: &'static str,
        message: &'static str,
    },
    FileTransferOffer {
        transfer_id: Uuid,
        conversation_id: String,
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
        file_name: String,
        mime_type: String,
        file_size: u64,
        total_chunks: u32,
        chunk_size: u32,
        file_sha256: String,
        client_created_at: i64,
    },
    FileTransferResume {
        transfer_id: Uuid,
        conversation_id: String,
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
        file_name: String,
        mime_type: String,
        file_size: u64,
        total_chunks: u32,
        chunk_size: u32,
        file_sha256: String,
        client_created_at: i64,
    },
    FileTransferStatus {
        transfer_id: Uuid,
        status: &'static str,
    },
    FileTransferAccept {
        transfer_id: Uuid,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
        received_chunks: Vec<u32>,
    },
    FileChunkAck {
        transfer_id: Uuid,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
        chunk_index: u32,
        chunk_sha256: String,
    },
    FileTransferComplete {
        transfer_id: Uuid,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
        file_sha256: String,
    },
    FileTransferCancel {
        transfer_id: Uuid,
    },
    FileTransferError {
        transfer_id: Uuid,
        code: String,
        message: String,
    },
    HistoryTransferRequest {
        transfer_id: Uuid,
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
        signature: String,
    },
    HistoryTransferOffer {
        transfer_id: Uuid,
        snapshot_id: Uuid,
        snapshot_cutoff_cursor: String,
        total_blocks: u32,
        snapshot_hash: String,
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
        signature: String,
    },
    HistoryTransferBlock {
        transfer_id: Uuid,
        snapshot_id: Uuid,
        block_id: String,
        operation_id: String,
        block_index: u32,
        total_blocks: u32,
        block_hash: String,
        payload: String,
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
        signature: String,
    },
    HistoryTransferAck {
        transfer_id: Uuid,
        snapshot_id: Uuid,
        block_id: String,
        operation_id: String,
        block_index: u32,
        block_hash: String,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
        signature: String,
    },
    HistoryTransferResume {
        transfer_id: Uuid,
        snapshot_id: Uuid,
        received_blocks: Vec<u32>,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
        signature: String,
    },
    HistoryTransferCancel {
        transfer_id: Uuid,
        reason: String,
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
        signature: String,
    },
    HistoryTransferComplete {
        transfer_id: Uuid,
        snapshot_id: Uuid,
        snapshot_hash: String,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
        signature: String,
    },
    CallInvite {
        #[serde(flatten)]
        envelope: CallServerEnvelope,
        #[serde(skip_serializing_if = "Option::is_none")]
        payload: Option<serde_json::Value>,
    },
    CallRinging {
        #[serde(flatten)]
        envelope: CallServerEnvelope,
        #[serde(skip_serializing_if = "Option::is_none")]
        payload: Option<serde_json::Value>,
    },
    CallAccept {
        #[serde(flatten)]
        envelope: CallServerEnvelope,
        #[serde(skip_serializing_if = "Option::is_none")]
        payload: Option<serde_json::Value>,
    },
    CallReject {
        #[serde(flatten)]
        envelope: CallServerEnvelope,
        #[serde(skip_serializing_if = "Option::is_none")]
        payload: Option<serde_json::Value>,
    },
    CallBusy {
        #[serde(flatten)]
        envelope: CallServerEnvelope,
        #[serde(skip_serializing_if = "Option::is_none")]
        payload: Option<serde_json::Value>,
    },
    CallOffer {
        #[serde(flatten)]
        envelope: CallServerEnvelope,
        #[serde(skip_serializing_if = "Option::is_none")]
        payload: Option<serde_json::Value>,
    },
    CallAnswer {
        #[serde(flatten)]
        envelope: CallServerEnvelope,
        #[serde(skip_serializing_if = "Option::is_none")]
        payload: Option<serde_json::Value>,
    },
    IceCandidate {
        #[serde(flatten)]
        envelope: CallServerEnvelope,
        #[serde(skip_serializing_if = "Option::is_none")]
        payload: Option<serde_json::Value>,
    },
    CallEnd {
        #[serde(flatten)]
        envelope: CallServerEnvelope,
        #[serde(skip_serializing_if = "Option::is_none")]
        payload: Option<serde_json::Value>,
    },
    CallCancel {
        #[serde(flatten)]
        envelope: CallServerEnvelope,
        #[serde(skip_serializing_if = "Option::is_none")]
        payload: Option<serde_json::Value>,
    },
    CallTerminationAck {
        #[serde(flatten)]
        envelope: CallServerEnvelope,
    },
    CallTimeout {
        #[serde(flatten)]
        envelope: CallServerEnvelope,
        #[serde(skip_serializing_if = "Option::is_none")]
        payload: Option<serde_json::Value>,
    },
    CallConnected {
        #[serde(flatten)]
        envelope: CallServerEnvelope,
    },
    CallInvitationCancelled {
        #[serde(flatten)]
        envelope: CallServerEnvelope,
        #[serde(skip_serializing_if = "Option::is_none")]
        payload: Option<serde_json::Value>,
    },
}

impl ServerEvent {
    pub fn json(&self) -> String {
        serde_json::to_string(self).expect("serializing a fixed server event cannot fail")
    }
}

#[cfg(test)]
mod tests {
    use super::{
        CALL_PROTOCOL_VERSION, CallKind, CallServerEnvelope, ClientEvent, ContactNameEntry,
        ServerEvent,
    };
    use crate::profile::ProfileAvatarManifest;
    use serde_json::Value;
    use uuid::Uuid;

    #[test]
    fn delivery_keeps_the_ciphertext_payload_opaque() {
        let ciphertext = "mls-envelope-base64url-example";
        let payload = ServerEvent::Delivery {
            message_id: Uuid::from_u128(1),
            operation_id: Uuid::from_u128(1),
            conversation_id: Some("conversation-1".to_owned()),
            sender_identity_id: Uuid::from_u128(2),
            sender_device_id: Uuid::from_u128(3),
            recipient_identity_id: Uuid::from_u128(4),
            recipient_device_id: Uuid::from_u128(5),
            encrypted_payload: ciphertext.to_owned(),
            client_created_at: Some(1_700_000_000_000),
            sender_sequence: Some(7),
            accepted_at: 1_700_000_000_100,
        }
        .json();
        let decoded: Value = serde_json::from_str(&payload).unwrap();

        assert_eq!(decoded["encrypted_payload"], ciphertext);
        assert_eq!(decoded["client_created_at"], 1_700_000_000_000_u64);
        assert_eq!(decoded["sender_sequence"], 7_u64);
        assert!(!payload.contains("plaintext"));
    }

    #[test]
    fn contact_name_sync_frames_are_scoped_to_the_owner_identity() {
        let owner_identity_id = Uuid::from_u128(1);
        let contact_identity_id = Uuid::from_u128(2);
        let device_id = Uuid::from_u128(3);
        let request_id = Uuid::from_u128(4);
        let request: ClientEvent = serde_json::from_value(serde_json::json!({
            "type": "contact_names_sync_request",
            "request_id": request_id,
        }))
        .unwrap();
        assert!(matches!(
            request,
            ClientEvent::ContactNamesSyncRequest { .. }
        ));

        let state: ClientEvent = serde_json::from_value(serde_json::json!({
            "type": "contact_names_sync_state",
            "request_id": request_id,
            "contacts": [{
                "contact_identity_id": contact_identity_id,
                "contact_identity_ref": "jchat:identity:v1:ed25519-sha256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
                "local_name": "Mi contacto",
            }],
        }))
        .unwrap();
        assert!(matches!(state, ClientEvent::ContactNamesSyncState { .. }));

        let frame = ServerEvent::ContactNamesSyncState {
            request_id,
            owner_identity_id,
            contacts: vec![ContactNameEntry {
                contact_identity_id,
                contact_identity_ref: Some(
                    "jchat:identity:v1:ed25519-sha256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
                        .to_owned(),
                ),
                local_name: Some("Mi contacto".to_owned()),
            }],
        }
        .json();
        let decoded: Value = serde_json::from_str(&frame).unwrap();
        assert_eq!(decoded["owner_identity_id"], owner_identity_id.to_string());
        assert_eq!(
            decoded["contacts"][0]["contact_identity_id"],
            contact_identity_id.to_string()
        );
        assert_eq!(
            decoded["contacts"][0]["contact_identity_ref"],
            "jchat:identity:v1:ed25519-sha256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
        );
        assert_eq!(decoded["contacts"][0]["local_name"], "Mi contacto");

        let request_frame = ServerEvent::ContactNamesSyncRequest {
            request_id,
            requester_identity_id: owner_identity_id,
            requester_device_id: device_id,
        }
        .json();
        let decoded_request: Value = serde_json::from_str(&request_frame).unwrap();
        assert_eq!(
            decoded_request["requester_identity_id"],
            owner_identity_id.to_string()
        );
    }

    #[test]
    fn acknowledgment_binds_operation_and_exact_recipient_device() {
        let message_id = Uuid::from_u128(1);
        let operation_id = Uuid::from_u128(6);
        let recipient_identity_id = Uuid::from_u128(4);
        let recipient_device_id = Uuid::from_u128(5);
        let payload = ServerEvent::Acknowledgment {
            message_id,
            operation_id,
            sender_identity_id: Uuid::from_u128(2),
            sender_device_id: Uuid::from_u128(3),
            recipient_identity_id,
            recipient_device_id,
            status: "delivered",
            accepted_at: None,
        }
        .json();
        let decoded: Value = serde_json::from_str(&payload).unwrap();

        assert_eq!(decoded["message_id"], message_id.to_string());
        assert_eq!(decoded["operation_id"], operation_id.to_string());
        assert_eq!(
            decoded["recipient_identity_id"],
            recipient_identity_id.to_string()
        );
        assert_eq!(
            decoded["recipient_device_id"],
            recipient_device_id.to_string()
        );
        assert_eq!(decoded["status"], "delivered");
    }

    #[test]
    fn read_event_keeps_message_and_sender_identifiers() {
        let message_id = Uuid::from_u128(1);
        let sender_identity_id = Uuid::from_u128(2);
        let sender_device_id = Uuid::from_u128(3);
        let payload = ServerEvent::Read {
            message_id,
            operation_id: message_id,
            sender_identity_id,
            sender_device_id,
            recipient_identity_id: Uuid::from_u128(4),
            recipient_device_id: Uuid::from_u128(5),
        }
        .json();
        let decoded: Value = serde_json::from_str(&payload).unwrap();

        assert_eq!(decoded["type"], "read");
        assert_eq!(decoded["message_id"], message_id.to_string());
        assert_eq!(
            decoded["sender_identity_id"],
            sender_identity_id.to_string()
        );
        assert_eq!(decoded["sender_device_id"], sender_device_id.to_string());
        assert_eq!(decoded["operation_id"], message_id.to_string());
        assert_eq!(
            decoded["recipient_identity_id"],
            Uuid::from_u128(4).to_string()
        );
        assert_eq!(
            decoded["recipient_device_id"],
            Uuid::from_u128(5).to_string()
        );
    }

    #[test]
    fn deletion_confirmation_is_relayable_without_message_content() {
        let message_id = Uuid::from_u128(1);
        let sender_identity_id = Uuid::from_u128(2);
        let recipient_identity_id = Uuid::from_u128(3);
        let deleted_at = 1_700_000_000_100;
        let payload = ServerEvent::MessageDeletionConfirmation {
            message_id,
            sender_identity_id,
            recipient_identity_id,
            client_created_at: 1_700_000_000_000,
            deleted_at,
            status: "deleted".to_owned(),
            diagnostic: None,
        }
        .json();
        let decoded: Value = serde_json::from_str(&payload).unwrap();

        assert_eq!(decoded["type"], "message_deletion_confirmation");
        assert_eq!(decoded["message_id"], message_id.to_string());
        assert_eq!(
            decoded["sender_identity_id"],
            sender_identity_id.to_string()
        );
        assert_eq!(
            decoded["recipient_identity_id"],
            recipient_identity_id.to_string()
        );
        assert_eq!(decoded["status"], "deleted");
        assert!(decoded.get("encrypted_payload").is_none());

        let request: ClientEvent = serde_json::from_value(serde_json::json!({
            "type": "confirm_message_deletion",
            "message_id": message_id,
            "sender_identity_id": sender_identity_id,
            "client_created_at": 1_700_000_000_000_u64,
            "deleted_at": deleted_at,
            "status": "deleted",
            "diagnostic": "SQLiteException: test"
        }))
        .unwrap();
        assert!(matches!(
            request,
            ClientEvent::ConfirmMessageDeletion { status, diagnostic, .. }
                if status == "deleted" && diagnostic.as_deref() == Some("SQLiteException: test")
        ));
    }

    #[test]
    fn recipient_online_keeps_only_the_recipient_route() {
        let recipient_identity_id = Uuid::from_u128(2);
        let recipient_device_id = Uuid::from_u128(3);
        let payload = ServerEvent::RecipientOnline {
            recipient_identity_id,
            recipient_device_id,
        }
        .json();
        let decoded: Value = serde_json::from_str(&payload).unwrap();

        assert_eq!(decoded["type"], "recipient_online");
        assert_eq!(
            decoded["recipient_identity_id"],
            recipient_identity_id.to_string()
        );
        assert_eq!(
            decoded["recipient_device_id"],
            recipient_device_id.to_string()
        );
        assert!(decoded.get("encrypted_payload").is_none());
    }

    #[test]
    fn profile_avatar_events_contain_metadata_without_image_bytes() {
        let manifest = ProfileAvatarManifest {
            identity_ref: "jchat:identity:v1:ed25519-sha256:".to_owned() + &"A".repeat(43),
            avatar_version: 1,
            update_id: Uuid::from_u128(1),
            previous_manifest_hash: String::new(),
            status: "AVAILABLE".to_owned(),
            image_sha256: "a".repeat(64),
            image_size_bytes: 123,
            mime_type: "image/jpeg".to_owned(),
            updated_at: 1_700_000_000_000,
            signing_device_id: Uuid::from_u128(2),
            signing_key_id: "dk1:example".to_owned(),
        };
        let payload = ServerEvent::ProfileAvatarUpdated {
            owner_identity_id: Uuid::from_u128(4),
            owner_user_id: Some("42".to_owned()),
            manifest,
            signature: "signature".to_owned(),
            policy: crate::profile::ProfileAvatarPolicy {
                owner_identity_ref: "jchat:identity:v1:ed25519-sha256:".to_owned()
                    + &"A".repeat(43),
                policy_version: 1,
                previous_policy_hash: String::new(),
                privacy_mode: "TLS_ONLY".to_owned(),
                recipient_identity_refs: vec![],
                signing_device_id: Uuid::from_u128(2),
                signing_key_id: "dk1:example".to_owned(),
            },
            policy_signature: "policy-signature".to_owned(),
        }
        .json();
        let decoded: Value = serde_json::from_str(&payload).unwrap();

        assert_eq!(decoded["type"], "profile_avatar_updated");
        assert_eq!(decoded["manifest"]["avatar_version"], 1);
        assert_eq!(decoded["manifest"]["image_size_bytes"], 123);
        assert!(decoded.get("image_bytes").is_none());
        assert!(!payload.contains("binary"));
    }

    #[test]
    fn file_transfer_control_events_use_snake_case_and_exact_fields() {
        let transfer_id = Uuid::from_u128(1);
        let sender_identity_id = Uuid::from_u128(4);
        let sender_device_id = Uuid::from_u128(5);
        let recipient_identity_id = Uuid::from_u128(2);
        let recipient_device_id = Uuid::from_u128(3);
        let request: ClientEvent = serde_json::from_value(serde_json::json!({
            "type": "file_transfer_start",
            "transfer_id": transfer_id,
            "conversation_id": "conversation",
            "recipient_identity_id": recipient_identity_id,
            "recipient_device_id": recipient_device_id,
            "file_name": "photo.bin",
            "mime_type": "application/octet-stream",
            "file_size": 5,
            "total_chunks": 1,
            "chunk_size": 8,
            "file_sha256": "a".repeat(64),
            "client_created_at": 1_700_000_000_000_i64
        }))
        .unwrap();
        assert!(matches!(request, ClientEvent::FileTransferStart { .. }));
        let legacy_request: ClientEvent = serde_json::from_value(serde_json::json!({
            "type": "file_transfer_start",
            "transfer_id": transfer_id,
            "conversation_id": "conversation",
            "recipient_identity_id": recipient_identity_id,
            "recipient_device_id": recipient_device_id,
            "file_name": "photo.bin",
            "mime_type": "application/octet-stream",
            "file_size": 5,
            "total_chunks": 1,
            "chunk_size": 8,
            "file_sha256": "a".repeat(64)
        }))
        .unwrap();
        assert!(matches!(
            legacy_request,
            ClientEvent::FileTransferStart {
                client_created_at: 0,
                ..
            }
        ));

        let event = ServerEvent::FileTransferStatus {
            transfer_id,
            status: "offered",
        }
        .json();
        let decoded: Value = serde_json::from_str(&event).unwrap();
        assert_eq!(decoded["type"], "file_transfer_status");
        assert_eq!(decoded["transfer_id"], transfer_id.to_string());
        assert_eq!(decoded["status"], "offered");

        let offer = ServerEvent::FileTransferOffer {
            transfer_id,
            conversation_id: "conversation".to_owned(),
            sender_identity_id,
            sender_device_id,
            recipient_identity_id,
            recipient_device_id,
            file_name: "photo.bin".to_owned(),
            mime_type: "application/octet-stream".to_owned(),
            file_size: 5,
            total_chunks: 1,
            chunk_size: 8,
            file_sha256: "a".repeat(64),
            client_created_at: 1_700_000_000_000,
        }
        .json();
        let decoded: Value = serde_json::from_str(&offer).unwrap();
        assert_eq!(decoded["type"], "file_transfer_offer");
        assert_eq!(
            decoded["recipient_identity_id"],
            recipient_identity_id.to_string()
        );
        assert_eq!(
            decoded["recipient_device_id"],
            recipient_device_id.to_string()
        );
        assert_eq!(
            decoded["sender_identity_id"],
            sender_identity_id.to_string()
        );
        assert_eq!(decoded["client_created_at"], 1_700_000_000_000_i64);
    }

    #[test]
    fn call_events_use_versioned_envelope_and_snake_case() {
        let request: ClientEvent = serde_json::from_value(serde_json::json!({
            "type": "call_invite",
            "protocol_version": CALL_PROTOCOL_VERSION,
            "call_id": Uuid::from_u128(1),
            "event_id": Uuid::from_u128(2),
            "recipient_identity_id": Uuid::from_u128(3),
            "recipient_device_id": Uuid::from_u128(4),
            "kind": "VOICE",
            "created_at": 1_700_000_000_000_u64,
            "expires_at": 1_700_000_030_000_u64,
            "payload": {"reason": "test"}
        }))
        .unwrap();
        assert!(matches!(request, ClientEvent::CallInvite { .. }));
        let heartbeat: ClientEvent = serde_json::from_value(serde_json::json!({
            "type": "call_heartbeat",
            "protocol_version": CALL_PROTOCOL_VERSION,
            "call_id": Uuid::from_u128(1),
            "event_id": Uuid::from_u128(8),
            "recipient_identity_id": Uuid::from_u128(3),
            "recipient_device_id": Uuid::from_u128(4),
            "kind": "VOICE",
            "created_at": 1_700_000_000_000_u64,
            "expires_at": 1_700_000_030_000_u64
        }))
        .unwrap();
        assert!(matches!(heartbeat, ClientEvent::CallHeartbeat { .. }));
        let connected: ClientEvent = serde_json::from_value(serde_json::json!({
            "type": "call_connected",
            "protocol_version": CALL_PROTOCOL_VERSION,
            "call_id": Uuid::from_u128(1),
            "event_id": Uuid::from_u128(9),
            "recipient_identity_id": Uuid::from_u128(3),
            "recipient_device_id": Uuid::from_u128(4),
            "kind": "VOICE",
            "created_at": 1_700_000_000_000_u64,
            "expires_at": 1_700_000_030_000_u64
        }))
        .unwrap();
        assert!(matches!(connected, ClientEvent::CallConnected { .. }));
        let termination_ack: ClientEvent = serde_json::from_value(serde_json::json!({
            "type": "call_termination_ack",
            "protocol_version": CALL_PROTOCOL_VERSION,
            "call_id": Uuid::from_u128(1),
            "event_id": Uuid::from_u128(10),
            "recipient_identity_id": Uuid::from_u128(3),
            "recipient_device_id": Uuid::from_u128(4),
            "kind": "VOICE",
            "created_at": 1_700_000_000_000_u64,
            "expires_at": 1_700_000_030_000_u64
        }))
        .unwrap();
        assert!(matches!(
            termination_ack,
            ClientEvent::CallTerminationAck { .. }
        ));

        let event = ServerEvent::CallOffer {
            envelope: CallServerEnvelope {
                protocol_version: CALL_PROTOCOL_VERSION,
                call_id: Uuid::from_u128(1),
                event_id: Uuid::from_u128(5),
                sender_identity_id: Uuid::from_u128(6),
                sender_device_id: Uuid::from_u128(7),
                recipient_identity_id: Uuid::from_u128(3),
                recipient_device_id: Some(Uuid::from_u128(4)),
                kind: CallKind::Voice,
                created_at: 1_700_000_000_000,
                expires_at: 1_700_000_030_000,
            },
            payload: Some(serde_json::json!({"sdp": "redacted"})),
        }
        .json();
        let decoded: Value = serde_json::from_str(&event).unwrap();
        assert_eq!(decoded["type"], "call_offer");
        assert_eq!(decoded["protocol_version"], CALL_PROTOCOL_VERSION);
        assert_eq!(decoded["kind"], "VOICE");
        assert_eq!(decoded["call_id"], Uuid::from_u128(1).to_string());
        assert_eq!(
            decoded["recipient_device_id"],
            Uuid::from_u128(4).to_string()
        );

        let termination_ack = ServerEvent::CallTerminationAck {
            envelope: CallServerEnvelope {
                protocol_version: CALL_PROTOCOL_VERSION,
                call_id: Uuid::from_u128(1),
                event_id: Uuid::from_u128(11),
                sender_identity_id: Uuid::from_u128(6),
                sender_device_id: Uuid::from_u128(7),
                recipient_identity_id: Uuid::from_u128(3),
                recipient_device_id: Some(Uuid::from_u128(4)),
                kind: CallKind::Voice,
                created_at: 1_700_000_000_000,
                expires_at: 1_700_000_030_000,
            },
        }
        .json();
        let decoded: Value = serde_json::from_str(&termination_ack).unwrap();
        assert_eq!(decoded["type"], "call_termination_ack");
        assert_eq!(
            decoded["recipient_identity_id"],
            Uuid::from_u128(3).to_string()
        );
    }
}
