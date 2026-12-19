use crate::config::Settings;
use dashmap::DashMap;
use std::{
    collections::BTreeMap,
    sync::atomic::{AtomicUsize, Ordering},
    time::{Duration, Instant},
};
use uuid::Uuid;

#[derive(Clone, Debug)]
pub struct PendingMessage {
    pub message_id: Uuid,
    pub operation_id: Uuid,
    pub conversation_id: Option<String>,
    pub sender_identity_id: Uuid,
    pub sender_device_id: Uuid,
    pub recipient_identity_id: Uuid,
    pub recipient_device_id: Uuid,
    pub client_created_at: Option<u64>,
    pub sender_sequence: Option<u64>,
    pub encrypted_payload: String,
    pub accepted_at: u64,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum AcceptOutcome {
    Accepted,
    Duplicate,
    Capacity,
}

pub trait MessageDeliveryStore: Send + Sync {
    fn accept(&self, message: PendingMessage) -> AcceptOutcome;
    fn pending_for(
        &self,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
    ) -> Vec<PendingMessage>;
    fn confirm(
        &self,
        message_id: Uuid,
        operation_id: Uuid,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
    ) -> bool;
    fn expire(&self, now: Instant) -> usize;
    fn metrics(&self) -> StoreMetrics;
}

#[derive(Clone, Copy, Debug, Default)]
pub struct StoreMetrics {
    pub pending_messages: usize,
    pub pending_bytes: usize,
    pub queues: usize,
    pub expired_messages: usize,
    pub capacity_rejections: usize,
}

#[derive(Default)]
pub struct NoPersistenceStore;

impl MessageDeliveryStore for NoPersistenceStore {
    fn accept(&self, _message: PendingMessage) -> AcceptOutcome {
        AcceptOutcome::Accepted
    }

    fn pending_for(
        &self,
        _recipient_identity_id: Uuid,
        _recipient_device_id: Uuid,
    ) -> Vec<PendingMessage> {
        Vec::new()
    }

    fn confirm(
        &self,
        _message_id: Uuid,
        _operation_id: Uuid,
        _recipient_identity_id: Uuid,
        _recipient_device_id: Uuid,
    ) -> bool {
        false
    }

    fn expire(&self, _now: Instant) -> usize {
        0
    }

    fn metrics(&self) -> StoreMetrics {
        StoreMetrics::default()
    }
}

#[derive(Clone)]
struct QueueEntry {
    message: PendingMessage,
    expires_at: Instant,
    payload_bytes: usize,
}

pub struct RamMessageStore {
    queues: DashMap<(Uuid, Uuid), BTreeMap<(u64, String, String, u64, Uuid), QueueEntry>>,
    message_keys: DashMap<Uuid, (Uuid, Uuid)>,
    global_bytes: AtomicUsize,
    ttl: Duration,
    max_messages_per_recipient: usize,
    max_bytes_per_recipient: usize,
    max_bytes_global: usize,
    expired_messages: AtomicUsize,
    capacity_rejections: AtomicUsize,
}

impl RamMessageStore {
    pub fn from_settings(settings: &Settings) -> Self {
        Self {
            queues: DashMap::new(),
            message_keys: DashMap::new(),
            global_bytes: AtomicUsize::new(0),
            ttl: Duration::from_secs(settings.ram_message_ttl_seconds),
            max_messages_per_recipient: settings.ram_max_messages_per_recipient,
            max_bytes_per_recipient: settings.ram_max_bytes_per_recipient,
            max_bytes_global: settings.ram_max_bytes_global,
            expired_messages: AtomicUsize::new(0),
            capacity_rejections: AtomicUsize::new(0),
        }
    }

    fn order_key(message: &PendingMessage) -> (u64, String, String, u64, Uuid) {
        (
            message.client_created_at.unwrap_or(u64::MAX),
            message.sender_identity_id.to_string(),
            message.sender_device_id.to_string(),
            message.sender_sequence.unwrap_or(0),
            message.message_id,
        )
    }

    fn remove_entry(&self, recipient_key: (Uuid, Uuid), message_id: Uuid) -> Option<QueueEntry> {
        let mut queue = self.queues.get_mut(&recipient_key)?;
        let entry = queue.iter().find_map(|(order_key, entry)| {
            (entry.message.message_id == message_id
                || entry.message.operation_id == message_id)
                .then(|| order_key.clone())
        })?;
        let removed = queue.remove(&entry)?;
        if queue.is_empty() {
            drop(queue);
            self.queues.remove(&recipient_key);
        }
        self.global_bytes
            .fetch_sub(removed.payload_bytes, Ordering::Relaxed);
        self.message_keys.remove(&message_id);
        Some(removed)
    }
}

impl MessageDeliveryStore for RamMessageStore {
    fn accept(&self, message: PendingMessage) -> AcceptOutcome {
        if self.message_keys.contains_key(&message.message_id) {
            return AcceptOutcome::Duplicate;
        }
        let recipient_key = (message.recipient_identity_id, message.recipient_device_id);
        let payload_bytes = message.encrypted_payload.len();
        let mut queue = self.queues.entry(recipient_key).or_default();
        let queue_bytes = queue
            .values()
            .map(|entry| entry.payload_bytes)
            .sum::<usize>();
        if queue.len() >= self.max_messages_per_recipient
            || queue_bytes.saturating_add(payload_bytes) > self.max_bytes_per_recipient
            || self
                .global_bytes
                .load(Ordering::Relaxed)
                .saturating_add(payload_bytes)
                > self.max_bytes_global
        {
            drop(queue);
            self.capacity_rejections.fetch_add(1, Ordering::Relaxed);
            return AcceptOutcome::Capacity;
        }
        let order_key = Self::order_key(&message);
        queue.insert(
            order_key,
            QueueEntry {
                message: message.clone(),
                expires_at: Instant::now() + self.ttl,
                payload_bytes,
            },
        );
        self.message_keys.insert(message.message_id, recipient_key);
        self.global_bytes
            .fetch_add(payload_bytes, Ordering::Relaxed);
        AcceptOutcome::Accepted
    }

    fn pending_for(
        &self,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
    ) -> Vec<PendingMessage> {
        self.queues
            .get(&(recipient_identity_id, recipient_device_id))
            .map(|queue| queue.values().map(|entry| entry.message.clone()).collect())
            .unwrap_or_default()
    }

    fn confirm(
        &self,
        message_id: Uuid,
        operation_id: Uuid,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
    ) -> bool {
        self.remove_entry((recipient_identity_id, recipient_device_id), message_id)
            .or_else(|| {
                self.remove_entry((recipient_identity_id, recipient_device_id), operation_id)
            })
            .is_some()
    }

    fn expire(&self, now: Instant) -> usize {
        let mut expired = 0;
        let keys = self
            .queues
            .iter()
            .map(|entry| *entry.key())
            .collect::<Vec<_>>();
        for key in keys {
            let message_ids = self
                .queues
                .get(&key)
                .map(|queue| {
                    queue
                        .values()
                        .filter(|entry| entry.expires_at <= now)
                        .map(|entry| entry.message.message_id)
                        .collect::<Vec<_>>()
                })
                .unwrap_or_default();
            for message_id in message_ids {
                if self.remove_entry(key, message_id).is_some() {
                    expired += 1;
                }
            }
        }
        self.expired_messages.fetch_add(expired, Ordering::Relaxed);
        expired
    }

    fn metrics(&self) -> StoreMetrics {
        let pending_messages = self.message_keys.len();
        StoreMetrics {
            pending_messages,
            pending_bytes: self.global_bytes.load(Ordering::Relaxed),
            queues: self.queues.len(),
            expired_messages: self.expired_messages.load(Ordering::Relaxed),
            capacity_rejections: self.capacity_rejections.load(Ordering::Relaxed),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::{AcceptOutcome, MessageDeliveryStore, RamMessageStore};
    use crate::config::{MessagePersistenceMode, Settings};
    use std::time::{Duration, Instant};
    use uuid::Uuid;

    fn settings() -> Settings {
        Settings {
            bind_address: "127.0.0.1:9020".to_owned(),
            jwt_issuer: "test".to_owned(),
            jwt_audience: "test".to_owned(),
            jwt_key_id: "test".to_owned(),
            jwt_public_key: Vec::new(),
            admin_token: None,
            max_connections_per_device: 3,
            max_message_bytes: 1024,
            max_file_size_bytes: 3 * 1024 * 1024 * 1024,
            file_chunk_size_bytes: 256 * 1024,
            max_active_file_transfers: 4096,
            outbound_queue_capacity: 128,
            heartbeat_seconds: 20,
            heartbeat_timeout_seconds: 60,
            call_invitation_ttl_seconds: 30,
            call_active_lease_seconds: 120,
            call_recovery_grace_seconds: 30,
            call_cleanup_interval_seconds: 1,
            message_persistence_mode: MessagePersistenceMode::Ram,
            ram_message_ttl_seconds: 60,
            ram_max_messages_per_recipient: 2,
            ram_max_bytes_per_recipient: 100,
            ram_max_bytes_global: 200,
            ram_cleanup_interval_seconds: 1,
            notification_base_url: "http://127.0.0.1:9016".to_owned(),
            authorization_base_url: "http://127.0.0.1:9016".to_owned(),
            authorization_token: None,
        }
    }

    fn message(id: Uuid, payload: &str) -> super::PendingMessage {
        super::PendingMessage {
            message_id: id,
            operation_id: id,
            conversation_id: Some("conversation".to_owned()),
            sender_identity_id: Uuid::from_u128(1),
            sender_device_id: Uuid::from_u128(2),
            recipient_identity_id: Uuid::from_u128(3),
            recipient_device_id: Uuid::from_u128(4),
            client_created_at: Some(1_700_000_000_000),
            sender_sequence: Some(1),
            encrypted_payload: payload.to_owned(),
            accepted_at: 1_700_000_000_100,
        }
    }

    #[test]
    fn ram_store_deduplicates_and_confirms_once() {
        let store = RamMessageStore::from_settings(&settings());
        let id = Uuid::new_v4();
        assert_eq!(store.accept(message(id, "one")), AcceptOutcome::Accepted);
        assert_eq!(store.accept(message(id, "one")), AcceptOutcome::Duplicate);
        assert!(store.confirm(id, id, Uuid::from_u128(3), Uuid::from_u128(4)));
        assert!(!store.confirm(id, id, Uuid::from_u128(3), Uuid::from_u128(4)));
    }

    #[test]
    fn ram_store_enforces_per_recipient_capacity() {
        let store = RamMessageStore::from_settings(&settings());
        assert_eq!(
            store.accept(message(Uuid::new_v4(), "one")),
            AcceptOutcome::Accepted
        );
        assert_eq!(
            store.accept(message(Uuid::new_v4(), "two")),
            AcceptOutcome::Accepted
        );
        assert_eq!(
            store.accept(message(Uuid::new_v4(), "three")),
            AcceptOutcome::Capacity
        );
    }

    #[test]
    fn ram_store_expires_only_old_entries() {
        let store = RamMessageStore::from_settings(&settings());
        let id = Uuid::new_v4();
        assert_eq!(store.accept(message(id, "one")), AcceptOutcome::Accepted);
        assert_eq!(store.expire(Instant::now() + Duration::from_secs(61)), 1);
        assert!(
            store
                .pending_for(Uuid::from_u128(3), Uuid::from_u128(4))
                .is_empty()
        );
    }

    #[test]
    fn ram_store_orders_five_messages_by_the_shared_tie_breakers() {
        let mut config = settings();
        config.ram_max_messages_per_recipient = 5;
        let store = RamMessageStore::from_settings(&config);
        let recipient = Uuid::from_u128(3);
        let recipient_device = Uuid::from_u128(4);
        for sequence in 1..=5 {
            let mut pending = message(Uuid::new_v4(), "payload");
            pending.client_created_at = Some(1_700_000_000_000 + sequence);
            pending.sender_sequence = Some(sequence);
            assert_eq!(store.accept(pending), AcceptOutcome::Accepted);
        }

        let pending = store.pending_for(recipient, recipient_device);
        assert_eq!(
            pending
                .iter()
                .map(|entry| entry.sender_sequence)
                .collect::<Vec<_>>(),
            vec![Some(1), Some(2), Some(3), Some(4), Some(5)]
        );
    }

    #[test]
    fn ram_store_orders_cross_device_messages_deterministically() {
        let store = RamMessageStore::from_settings(&settings());
        let recipient = Uuid::from_u128(3);
        let recipient_device = Uuid::from_u128(4);
        let mut first = message(Uuid::from_u128(10), "first");
        first.sender_identity_id = Uuid::from_u128(1);
        first.sender_device_id = Uuid::from_u128(2);
        first.client_created_at = Some(1_700_000_000_000);
        first.sender_sequence = Some(1);
        let mut second = message(Uuid::from_u128(11), "second");
        second.sender_identity_id = Uuid::from_u128(5);
        second.sender_device_id = Uuid::from_u128(6);
        second.client_created_at = Some(1_700_000_000_000);
        second.sender_sequence = Some(1);

        assert_eq!(store.accept(second), AcceptOutcome::Accepted);
        assert_eq!(store.accept(first), AcceptOutcome::Accepted);
        let pending = store.pending_for(recipient, recipient_device);
        assert_eq!(pending[0].sender_identity_id, Uuid::from_u128(1));
        assert_eq!(pending[1].sender_identity_id, Uuid::from_u128(5));
    }
}
