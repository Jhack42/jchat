use dashmap::DashMap;
use serde::Serialize;
use std::{
    collections::HashMap,
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};
use tokio::sync::mpsc;
use uuid::Uuid;

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ConnectionInfo {
    pub connection_id: Uuid,
    pub user_id: Option<String>,
    pub username: Option<String>,
    pub identity_id: Uuid,
    pub identity_ref: Option<String>,
    pub device_id: Uuid,
    pub device_name: Option<String>,
    pub session_id: Option<String>,
    pub jti: Option<String>,
    pub platform: Option<String>,
    pub connected_at: u64,
    pub last_activity_at: u64,
    pub state: &'static str,
}

struct Connection {
    sender: mpsc::Sender<String>,
    binary_sender: Option<mpsc::Sender<Vec<u8>>>,
    info: ConnectionInfo,
}

#[derive(Default)]
pub struct ConnectionManager {
    devices: DashMap<(Uuid, Uuid), HashMap<Uuid, Connection>>,
}

impl ConnectionManager {
    pub fn register(
        &self,
        info: ConnectionInfo,
        sender: mpsc::Sender<String>,
        max_connections: usize,
    ) -> bool {
        self.register_inner(info, sender, None, max_connections)
    }

    pub fn register_with_binary(
        &self,
        info: ConnectionInfo,
        sender: mpsc::Sender<String>,
        binary_sender: mpsc::Sender<Vec<u8>>,
        max_connections: usize,
    ) -> bool {
        self.register_inner(info, sender, Some(binary_sender), max_connections)
    }

    fn register_inner(
        &self,
        info: ConnectionInfo,
        sender: mpsc::Sender<String>,
        binary_sender: Option<mpsc::Sender<Vec<u8>>>,
        max_connections: usize,
    ) -> bool {
        let key = (info.identity_id, info.device_id);
        let mut connections = self.devices.entry(key).or_default();
        if connections.len() >= max_connections {
            return false;
        }
        connections.insert(
            info.connection_id,
            Connection {
                sender,
                binary_sender,
                info,
            },
        );
        true
    }

    pub fn unregister(&self, identity_id: Uuid, device_id: Uuid, connection_id: Uuid) -> bool {
        if let Some(mut connections) = self.devices.get_mut(&(identity_id, device_id)) {
            connections.remove(&connection_id);
            if connections.is_empty() {
                drop(connections);
                self.devices.remove(&(identity_id, device_id));
                return true;
            }
        }
        false
    }

    pub fn disconnect_device(&self, identity_id: Uuid, device_id: Uuid, message: &str) -> usize {
        let connections = match self.devices.remove(&(identity_id, device_id)) {
            Some((_, connections)) => connections,
            None => return 0,
        };
        connections
            .values()
            .filter(|connection| connection.sender.try_send(message.to_owned()).is_ok())
            .count()
    }

    pub fn deliver(&self, identity_id: Uuid, device_id: Uuid, message: &str) -> usize {
        self.devices
            .get(&(identity_id, device_id))
            .map(|connections| {
                connections
                    .values()
                    .filter(|connection| connection.sender.try_send(message.to_owned()).is_ok())
                    .count()
            })
            .unwrap_or(0)
    }

    pub fn deliver_identity(&self, identity_id: Uuid, message: &str) -> usize {
        self.devices
            .iter()
            .filter(|entry| entry.key().0 == identity_id)
            .map(|entry| {
                entry
                    .value()
                    .values()
                    .filter(|connection| connection.sender.try_send(message.to_owned()).is_ok())
                    .count()
            })
            .sum()
    }

    pub fn deliver_binary(&self, identity_id: Uuid, device_id: Uuid, frame: &[u8]) -> usize {
        self.devices
            .get(&(identity_id, device_id))
            .map(|connections| {
                connections
                    .values()
                    .find(|connection| {
                        connection
                            .binary_sender
                            .as_ref()
                            .is_some_and(|sender| sender.try_send(frame.to_vec()).is_ok())
                    })
                    .map_or(0, |_| 1)
            })
            .unwrap_or(0)
    }

    pub fn deliver_identity_ref(&self, identity_ref: &str, message: &str) -> usize {
        self.devices
            .iter()
            .map(|entry| {
                entry
                    .value()
                    .values()
                    .filter(|connection| {
                        connection.info.identity_ref.as_deref() == Some(identity_ref)
                    })
                    .filter(|connection| connection.sender.try_send(message.to_owned()).is_ok())
                    .count()
            })
            .sum()
    }

    pub fn connections_for_device(&self, identity_id: Uuid, device_id: Uuid) -> usize {
        self.devices
            .get(&(identity_id, device_id))
            .map(|connections| connections.len())
            .unwrap_or(0)
    }

    pub fn device_ids_for_identity(&self, identity_id: Uuid) -> Vec<Uuid> {
        self.devices
            .iter()
            .filter(|entry| entry.key().0 == identity_id)
            .map(|entry| entry.key().1)
            .collect::<std::collections::HashSet<_>>()
            .into_iter()
            .collect()
    }

    pub fn touch(&self, identity_id: Uuid, device_id: Uuid, connection_id: Uuid) {
        if let Some(mut connections) = self.devices.get_mut(&(identity_id, device_id)) {
            if let Some(connection) = connections.get_mut(&connection_id) {
                connection.info.last_activity_at = now_millis();
            }
        }
    }

    pub fn snapshot(&self) -> Vec<ConnectionInfo> {
        self.devices
            .iter()
            .flat_map(|entry| {
                entry
                    .value()
                    .values()
                    .map(|connection| connection.info.clone())
                    .collect::<Vec<_>>()
            })
            .collect()
    }

    pub fn connection(&self, connection_id: Uuid) -> Option<ConnectionInfo> {
        self.devices.iter().find_map(|entry| {
            entry
                .value()
                .get(&connection_id)
                .map(|connection| connection.info.clone())
        })
    }
}

pub fn now_millis() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis()
        .min(u64::MAX as u128) as u64
}

pub struct Deduplicator {
    entries: DashMap<(Uuid, Uuid, Uuid, Uuid), Instant>,
    ttl: Duration,
    max_entries: usize,
}

impl Default for Deduplicator {
    fn default() -> Self {
        Self {
            entries: DashMap::new(),
            ttl: Duration::from_secs(600),
            max_entries: 100_000,
        }
    }
}

impl Deduplicator {
    pub fn claim(&self, sender_id: Uuid, message_id: Uuid) -> bool {
        self.claim_for_route(sender_id, message_id, Uuid::nil(), Uuid::nil())
    }

    pub fn claim_for_route(
        &self,
        sender_id: Uuid,
        message_id: Uuid,
        recipient_id: Uuid,
        recipient_device_id: Uuid,
    ) -> bool {
        let now = Instant::now();
        let key = (sender_id, message_id, recipient_id, recipient_device_id);
        if self.entries.len() >= self.max_entries {
            self.entries
                .retain(|_, stored| now.duration_since(*stored) < self.ttl);
            if self.entries.len() >= self.max_entries && !self.entries.contains_key(&key) {
                return false;
            }
        }
        match self.entries.entry(key) {
            dashmap::mapref::entry::Entry::Occupied(mut entry) => {
                if now.duration_since(*entry.get()) >= self.ttl {
                    entry.insert(now);
                    true
                } else {
                    false
                }
            }
            dashmap::mapref::entry::Entry::Vacant(entry) => {
                entry.insert(now);
                true
            }
        }
    }

    pub fn release(&self, sender_id: Uuid, message_id: Uuid) {
        self.release_for_route(sender_id, message_id, Uuid::nil(), Uuid::nil());
    }

    pub fn release_for_route(
        &self,
        sender_id: Uuid,
        message_id: Uuid,
        recipient_id: Uuid,
        recipient_device_id: Uuid,
    ) {
        self.entries
            .remove(&(sender_id, message_id, recipient_id, recipient_device_id));
    }
}

pub struct DeliveryTracker {
    entries: DashMap<(Uuid, Uuid, Uuid, Uuid, Uuid), DeliveryRecord>,
    ttl: Duration,
    max_entries: usize,
}

struct DeliveryRecord {
    created_at: Instant,
    acknowledged: bool,
}

#[derive(Clone)]
struct WaitingSender {
    sender: mpsc::Sender<String>,
    created_at: Instant,
    exact_device: bool,
}

pub struct PresenceNotifier {
    entries: DashMap<(Uuid, Uuid, Uuid, Uuid, Uuid), WaitingSender>,
    ttl: Duration,
    max_entries: usize,
}

impl Default for PresenceNotifier {
    fn default() -> Self {
        Self {
            entries: DashMap::new(),
            ttl: Duration::from_secs(86_400),
            max_entries: 100_000,
        }
    }
}

impl PresenceNotifier {
    pub fn wait(
        &self,
        sender_id: Uuid,
        sender_device_id: Uuid,
        recipient_id: Uuid,
        recipient_device_id: Uuid,
        message_id: Uuid,
        outbound: mpsc::Sender<String>,
    ) -> bool {
        self.wait_with_device_scope(
            sender_id,
            sender_device_id,
            recipient_id,
            recipient_device_id,
            message_id,
            outbound,
            false,
        )
    }

    pub fn wait_for_device(
        &self,
        sender_id: Uuid,
        sender_device_id: Uuid,
        recipient_id: Uuid,
        recipient_device_id: Uuid,
        message_id: Uuid,
        outbound: mpsc::Sender<String>,
    ) -> bool {
        self.wait_with_device_scope(
            sender_id,
            sender_device_id,
            recipient_id,
            recipient_device_id,
            message_id,
            outbound,
            true,
        )
    }

    fn wait_with_device_scope(
        &self,
        sender_id: Uuid,
        sender_device_id: Uuid,
        recipient_id: Uuid,
        recipient_device_id: Uuid,
        message_id: Uuid,
        outbound: mpsc::Sender<String>,
        exact_device: bool,
    ) -> bool {
        let now = Instant::now();
        self.entries
            .retain(|_, waiting| now.duration_since(waiting.created_at) < self.ttl);
        let key = (
            recipient_id,
            recipient_device_id,
            sender_id,
            sender_device_id,
            message_id,
        );
        if self.entries.len() >= self.max_entries && !self.entries.contains_key(&key) {
            return false;
        }
        self.entries.insert(
            key,
            WaitingSender {
                sender: outbound,
                created_at: now,
                exact_device,
            },
        );
        true
    }

    pub fn release(
        &self,
        sender_id: Uuid,
        sender_device_id: Uuid,
        recipient_id: Uuid,
        recipient_device_id: Uuid,
        message_id: Uuid,
    ) {
        self.entries.remove(&(
            recipient_id,
            recipient_device_id,
            sender_id,
            sender_device_id,
            message_id,
        ));
    }

    pub fn notify_online(&self, recipient_id: Uuid, recipient_device_id: Uuid, event: &str) {
        let now = Instant::now();
        self.entries
            .retain(|_, waiting| now.duration_since(waiting.created_at) < self.ttl);
        let waiting = self
            .entries
            .iter()
            .filter(|entry| {
                let key = entry.key();
                key.0 == recipient_id
                    && (!entry.value().exact_device || key.1 == recipient_device_id)
            })
            .map(|entry| (*entry.key(), entry.value().sender.clone()))
            .collect::<Vec<_>>();
        for (key, sender) in waiting {
            if sender.try_send(event.to_owned()).is_ok() {
                self.entries.remove(&key);
            } else {
                self.entries.remove(&key);
            }
        }
    }
}

impl Default for DeliveryTracker {
    fn default() -> Self {
        Self {
            entries: DashMap::new(),
            ttl: Duration::from_secs(600),
            max_entries: 100_000,
        }
    }
}

impl DeliveryTracker {
    pub fn record(
        &self,
        sender_id: Uuid,
        sender_device_id: Uuid,
        recipient_id: Uuid,
        recipient_device_id: Uuid,
        operation_id: Uuid,
    ) -> bool {
        let now = Instant::now();
        let key = (
            sender_id,
            sender_device_id,
            recipient_id,
            recipient_device_id,
            operation_id,
        );
        if self.entries.len() >= self.max_entries {
            self.entries
                .retain(|_, stored| now.duration_since(stored.created_at) < self.ttl);
            if self.entries.len() >= self.max_entries && !self.entries.contains_key(&key) {
                return false;
            }
        }
        match self.entries.entry(key) {
            dashmap::mapref::entry::Entry::Occupied(mut entry) => {
                if now.duration_since(entry.get().created_at) >= self.ttl {
                    entry.insert(DeliveryRecord {
                        created_at: now,
                        acknowledged: false,
                    });
                    true
                } else {
                    false
                }
            }
            dashmap::mapref::entry::Entry::Vacant(entry) => {
                entry.insert(DeliveryRecord {
                    created_at: now,
                    acknowledged: false,
                });
                true
            }
        }
    }

    pub fn acknowledge(
        &self,
        sender_id: Uuid,
        sender_device_id: Uuid,
        recipient_id: Uuid,
        recipient_device_id: Uuid,
        operation_id: Uuid,
    ) -> bool {
        let Some(mut entry) = self.entries.get_mut(&(
            sender_id,
            sender_device_id,
            recipient_id,
            recipient_device_id,
            operation_id,
        )) else {
            return false;
        };
        if entry.acknowledged || entry.created_at.elapsed() >= self.ttl {
            return false;
        }
        entry.acknowledged = true;
        true
    }

    pub fn release(
        &self,
        sender_id: Uuid,
        sender_device_id: Uuid,
        recipient_id: Uuid,
        recipient_device_id: Uuid,
        operation_id: Uuid,
    ) {
        self.entries
            .remove(&(
                sender_id,
                sender_device_id,
                recipient_id,
                recipient_device_id,
                operation_id,
            ));
    }

    pub fn contains(
        &self,
        sender_id: Uuid,
        sender_device_id: Uuid,
        recipient_id: Uuid,
        recipient_device_id: Uuid,
        operation_id: Uuid,
    ) -> bool {
        self.entries
            .contains_key(&(
                sender_id,
                sender_device_id,
                recipient_id,
                recipient_device_id,
                operation_id,
            ))
    }
}

#[cfg(test)]
mod tests {
    use super::{
        ConnectionInfo, ConnectionManager, Deduplicator, DeliveryTracker, PresenceNotifier,
    };
    use std::time::{Duration, Instant};
    use tokio::sync::mpsc;
    use uuid::Uuid;

    #[test]
    fn deduplicator_refreshes_expired_claims() {
        let deduplicator = Deduplicator {
            entries: Default::default(),
            ttl: Duration::from_secs(1),
            max_entries: 10,
        };
        let sender = Uuid::new_v4();
        let message = Uuid::new_v4();
        deduplicator.entries.insert(
            (sender, message, Uuid::nil(), Uuid::nil()),
            Instant::now() - Duration::from_secs(2),
        );

        assert!(deduplicator.claim(sender, message));
        assert!(!deduplicator.claim(sender, message));
    }

    #[test]
    fn deduplicator_scopes_retries_to_the_exact_delivery_route() {
        let deduplicator = Deduplicator::default();
        let sender = Uuid::new_v4();
        let operation = Uuid::new_v4();
        let identity = Uuid::new_v4();
        let first_device = Uuid::new_v4();
        let second_device = Uuid::new_v4();

        assert!(deduplicator.claim_for_route(sender, operation, identity, first_device));
        assert!(!deduplicator.claim_for_route(sender, operation, identity, first_device));
        assert!(deduplicator.claim_for_route(sender, operation, identity, second_device));

        deduplicator.release_for_route(sender, operation, identity, first_device);
        assert!(deduplicator.claim_for_route(sender, operation, identity, first_device));
        assert!(!deduplicator.claim_for_route(sender, operation, identity, second_device));
    }

    #[test]
    fn connection_limit_and_delivery_are_scoped_to_device() {
        let manager = ConnectionManager::default();
        let identity = Uuid::new_v4();
        let device = Uuid::new_v4();
        let (sender, mut receiver) = mpsc::channel(1);

        assert!(manager.register(info(identity, device, Uuid::new_v4()), sender, 1));
        assert!(!manager.register(
            info(identity, device, Uuid::new_v4()),
            mpsc::channel(1).0,
            1
        ));
        assert_eq!(manager.deliver(identity, device, "packet"), 1);
        assert_eq!(receiver.try_recv().unwrap(), "packet");
    }

    #[test]
    fn binary_delivery_is_nonblocking_and_uses_bounded_channels() {
        let manager = ConnectionManager::default();
        let identity = Uuid::new_v4();
        let device = Uuid::new_v4();
        let (sender, _receiver) = mpsc::channel(1);
        let (binary_sender, mut binary_receiver) = mpsc::channel(4);
        assert!(manager.register_with_binary(
            info(identity, device, Uuid::new_v4()),
            sender,
            binary_sender,
            1
        ));

        for _ in 0..4 {
            assert_eq!(manager.deliver_binary(identity, device, b"frame"), 1);
        }
        assert_eq!(manager.deliver_binary(identity, device, b"overflow"), 0);
        assert_eq!(binary_receiver.try_recv().unwrap(), b"frame");
        assert_eq!(manager.deliver_binary(identity, device, b"next"), 1);
    }

    #[test]
    fn delivery_to_identity_reaches_every_active_authorized_device() {
        let manager = ConnectionManager::default();
        let identity = Uuid::new_v4();
        let first_device = Uuid::new_v4();
        let second_device = Uuid::new_v4();
        let (first_sender, mut first_receiver) = mpsc::channel(1);
        let (second_sender, mut second_receiver) = mpsc::channel(1);

        assert!(manager.register(
            info(identity, first_device, Uuid::new_v4()),
            first_sender,
            1
        ));
        assert!(manager.register(
            info(identity, second_device, Uuid::new_v4()),
            second_sender,
            1
        ));

        assert_eq!(manager.deliver_identity(identity, "packet"), 2);
        assert_eq!(first_receiver.try_recv().unwrap(), "packet");
        assert_eq!(second_receiver.try_recv().unwrap(), "packet");
    }

    #[test]
    fn delivery_to_device_reaches_only_the_requested_device() {
        let manager = ConnectionManager::default();
        let identity = Uuid::new_v4();
        let target_device = Uuid::new_v4();
        let other_device = Uuid::new_v4();
        let (target_sender, mut target_receiver) = mpsc::channel(1);
        let (other_sender, mut other_receiver) = mpsc::channel(1);

        assert!(manager.register(
            info(identity, target_device, Uuid::new_v4()),
            target_sender,
            1
        ));
        assert!(manager.register(
            info(identity, other_device, Uuid::new_v4()),
            other_sender,
            1
        ));

        assert_eq!(manager.deliver(identity, target_device, "packet"), 1);
        assert_eq!(target_receiver.try_recv().unwrap(), "packet");
        assert!(other_receiver.try_recv().is_err());
    }

    fn info(identity_id: Uuid, device_id: Uuid, connection_id: Uuid) -> ConnectionInfo {
        ConnectionInfo {
            connection_id,
            user_id: Some("42".to_owned()),
            username: Some("alice".to_owned()),
            identity_id,
            identity_ref: Some("jchat:identity:v1:ed25519-sha256:".to_owned() + &"a".repeat(43)),
            device_id,
            device_name: Some("Android".to_owned()),
            session_id: Some("session-1".to_owned()),
            jti: Some("token-jti-1".to_owned()),
            platform: Some("ANDROID".to_owned()),
            connected_at: 1,
            last_activity_at: 1,
            state: "CONNECTED",
        }
    }

    #[test]
    fn stores_and_updates_only_active_connection_metadata() {
        let manager = ConnectionManager::default();
        let identity_id = Uuid::new_v4();
        let device_id = Uuid::new_v4();
        let connection_id = Uuid::new_v4();
        let (sender, _receiver) = mpsc::channel(1);
        assert!(manager.register(info(identity_id, device_id, connection_id), sender, 1));

        manager.touch(identity_id, device_id, connection_id);
        let connection = manager
            .connection(connection_id)
            .expect("connection is active");
        assert_eq!(connection.user_id.as_deref(), Some("42"));
        assert_eq!(connection.state, "CONNECTED");
        assert!(connection.last_activity_at >= connection.connected_at);
        assert_eq!(manager.snapshot().len(), 1);

        assert!(manager.unregister(identity_id, device_id, connection_id));
        assert!(manager.connection(connection_id).is_none());
        assert!(manager.snapshot().is_empty());
    }

    #[test]
    fn delivery_acknowledgment_must_match_exact_device_and_operation() {
        let tracker = DeliveryTracker::default();
        let sender = Uuid::new_v4();
        let sender_device = Uuid::new_v4();
        let recipient = Uuid::new_v4();
        let recipient_device = Uuid::new_v4();
        let operation = Uuid::new_v4();

        assert!(tracker.record(
            sender,
            sender_device,
            recipient,
            recipient_device,
            operation,
        ));
        assert!(!tracker.acknowledge(
            sender,
            sender_device,
            Uuid::new_v4(),
            recipient_device,
            operation
        ));
        assert!(!tracker.acknowledge(
            sender,
            sender_device,
            recipient,
            Uuid::new_v4(),
            operation
        ));
        assert!(tracker.acknowledge(
            sender,
            sender_device,
            recipient,
            recipient_device,
            operation
        ));
        assert!(!tracker.acknowledge(
            sender,
            sender_device,
            recipient,
            recipient_device,
            operation
        ));
        assert!(tracker.contains(
            sender,
            sender_device,
            recipient,
            recipient_device,
            operation
        ));
        tracker.release(
            sender,
            sender_device,
            recipient,
            recipient_device,
            operation
        );
        assert!(!tracker.contains(
            sender,
            sender_device,
            recipient,
            recipient_device,
            operation
        ));
    }

    #[test]
    fn two_browsers_share_identity_but_do_not_confirm_each_other() {
        let tracker = DeliveryTracker::default();
        let sender = Uuid::new_v4();
        let sender_device = Uuid::new_v4();
        let shared_identity = Uuid::new_v4();
        let web_a = Uuid::new_v4();
        let web_b = Uuid::new_v4();
        let operation = Uuid::new_v4();

        assert!(tracker.record(
            sender,
            sender_device,
            shared_identity,
            web_a,
            operation,
        ));
        assert!(tracker.acknowledge(
            sender,
            sender_device,
            shared_identity,
            web_a,
            operation,
        ));
        assert!(!tracker.acknowledge(
            sender,
            sender_device,
            shared_identity,
            web_b,
            operation,
        ));
    }

    #[test]
    fn android_and_web_destination_devices_are_distinct() {
        let tracker = DeliveryTracker::default();
        let sender = Uuid::new_v4();
        let sender_device = Uuid::new_v4();
        let identity = Uuid::new_v4();
        let android = Uuid::new_v4();
        let web = Uuid::new_v4();
        let operation = Uuid::new_v4();

        assert!(tracker.record(
            sender,
            sender_device,
            identity,
            android,
            operation,
        ));
        assert!(tracker.record(
            sender,
            sender_device,
            identity,
            web,
            operation,
        ));
        assert!(tracker.acknowledge(
            sender,
            sender_device,
            identity,
            android,
            operation,
        ));
        assert!(tracker.acknowledge(
            sender,
            sender_device,
            identity,
            web,
            operation,
        ));
    }

    #[test]
    fn operation_retransmission_is_duplicate_safe() {
        let tracker = DeliveryTracker::default();
        let sender = Uuid::new_v4();
        let sender_device = Uuid::new_v4();
        let recipient = Uuid::new_v4();
        let recipient_device = Uuid::new_v4();
        let operation = Uuid::new_v4();

        assert!(tracker.record(
            sender,
            sender_device,
            recipient,
            recipient_device,
            operation,
        ));
        assert!(!tracker.record(
            sender,
            sender_device,
            recipient,
            recipient_device,
            operation,
        ));
        assert!(tracker.acknowledge(
            sender,
            sender_device,
            recipient,
            recipient_device,
            operation,
        ));
    }

    #[test]
    fn presence_notifier_alerts_only_the_waiting_sender() {
        let notifier = PresenceNotifier::default();
        let sender = Uuid::new_v4();
        let sender_device = Uuid::new_v4();
        let recipient = Uuid::new_v4();
        let recipient_device = Uuid::new_v4();
        let message = Uuid::new_v4();
        let (outbound, mut receiver) = mpsc::channel(1);

        assert!(notifier.wait(
            sender,
            sender_device,
            recipient,
            recipient_device,
            message,
            outbound,
        ));
        notifier.notify_online(recipient, recipient_device, "recipient_online");

        assert_eq!(receiver.try_recv().unwrap(), "recipient_online");
        assert!(!notifier.entries.contains_key(&(
            recipient,
            recipient_device,
            sender,
            sender_device,
            message
        )));
    }

    #[test]
    fn presence_notifier_waits_for_the_exact_recipient_device() {
        let notifier = PresenceNotifier::default();
        let sender = Uuid::new_v4();
        let sender_device = Uuid::new_v4();
        let recipient = Uuid::new_v4();
        let recipient_device = Uuid::new_v4();
        let other_device = Uuid::new_v4();
        let message = Uuid::new_v4();
        let (outbound, mut receiver) = mpsc::channel(1);

        assert!(notifier.wait_for_device(
            sender,
            sender_device,
            recipient,
            recipient_device,
            message,
            outbound,
        ));
        notifier.notify_online(recipient, other_device, "wrong_device");
        assert!(receiver.try_recv().is_err());
        assert!(notifier.entries.contains_key(&(
            recipient,
            recipient_device,
            sender,
            sender_device,
            message
        )));

        notifier.notify_online(recipient, recipient_device, "recipient_online");
        assert_eq!(receiver.try_recv().unwrap(), "recipient_online");
    }

    #[test]
    fn presence_notifier_keeps_identity_scope_for_message_waiters() {
        let notifier = PresenceNotifier::default();
        let sender = Uuid::new_v4();
        let sender_device = Uuid::new_v4();
        let recipient = Uuid::new_v4();
        let intended_device = Uuid::new_v4();
        let other_device = Uuid::new_v4();
        let message = Uuid::new_v4();
        let (outbound, mut receiver) = mpsc::channel(1);

        assert!(notifier.wait(
            sender,
            sender_device,
            recipient,
            intended_device,
            message,
            outbound,
        ));
        notifier.notify_online(recipient, other_device, "recipient_online");

        assert_eq!(receiver.try_recv().unwrap(), "recipient_online");
    }
}
