use serde::{Deserialize, Serialize};
use uuid::Uuid;

#[derive(Debug, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum ClientEvent {
    Send {
        message_id: Uuid,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
        encrypted_payload: String,
    },
    Acknowledgment {
        message_id: Uuid,
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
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
    Delivery {
        message_id: Uuid,
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
        encrypted_payload: String,
    },
    Acknowledgment {
        message_id: Uuid,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
        status: &'static str,
    },
    Error {
        code: &'static str,
        message: &'static str,
    },
}

impl ServerEvent {
    pub fn json(&self) -> String {
        serde_json::to_string(self).expect("serializing a fixed server event cannot fail")
    }
}
