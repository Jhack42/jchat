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
    Read {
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
    Read {
        message_id: Uuid,
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
    },
    RecipientOnline {
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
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

#[cfg(test)]
mod tests {
    use super::ServerEvent;
    use serde_json::Value;
    use uuid::Uuid;

    #[test]
    fn delivery_keeps_the_ciphertext_payload_opaque() {
        let ciphertext = "mls-envelope-base64url-example";
        let payload = ServerEvent::Delivery {
            message_id: Uuid::from_u128(1),
            sender_identity_id: Uuid::from_u128(2),
            sender_device_id: Uuid::from_u128(3),
            encrypted_payload: ciphertext.to_owned(),
        }
        .json();
        let decoded: Value = serde_json::from_str(&payload).unwrap();

        assert_eq!(decoded["encrypted_payload"], ciphertext);
        assert!(!payload.contains("plaintext"));
    }

    #[test]
    fn read_event_keeps_message_and_sender_identifiers() {
        let message_id = Uuid::from_u128(1);
        let sender_identity_id = Uuid::from_u128(2);
        let sender_device_id = Uuid::from_u128(3);
        let payload = ServerEvent::Read {
            message_id,
            sender_identity_id,
            sender_device_id,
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
}
