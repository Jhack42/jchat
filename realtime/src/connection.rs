use dashmap::DashMap;
use std::{
    collections::HashMap,
    time::{Duration, Instant},
};
use tokio::sync::mpsc;
use uuid::Uuid;

#[derive(Default)]
pub struct ConnectionManager {
    devices: DashMap<(Uuid, Uuid), HashMap<Uuid, mpsc::Sender<String>>>,
}

impl ConnectionManager {
    pub fn register(
        &self,
        identity_id: Uuid,
        device_id: Uuid,
        connection_id: Uuid,
        sender: mpsc::Sender<String>,
        max_connections: usize,
    ) -> bool {
        let mut connections = self.devices.entry((identity_id, device_id)).or_default();
        if connections.len() >= max_connections {
            return false;
        }
        connections.insert(connection_id, sender);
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

    pub fn deliver(&self, identity_id: Uuid, device_id: Uuid, message: &str) -> usize {
        self.devices
            .get(&(identity_id, device_id))
            .map(|connections| {
                connections
                    .values()
                    .filter(|sender| sender.try_send(message.to_owned()).is_ok())
                    .count()
            })
            .unwrap_or(0)
    }

    pub fn connections_for_device(&self, identity_id: Uuid, device_id: Uuid) -> usize {
        self.devices
            .get(&(identity_id, device_id))
            .map(|connections| connections.len())
            .unwrap_or(0)
    }
}

pub struct Deduplicator {
    entries: DashMap<(Uuid, Uuid), Instant>,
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
        let now = Instant::now();
        let key = (sender_id, message_id);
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
        self.entries.remove(&(sender_id, message_id));
    }
}

pub struct DeliveryTracker {
    entries: DashMap<(Uuid, Uuid, Uuid, Uuid, Uuid), Instant>,
    ttl: Duration,
    max_entries: usize,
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
        message_id: Uuid,
    ) -> bool {
        let now = Instant::now();
        let key = (
            sender_id,
            sender_device_id,
            recipient_id,
            recipient_device_id,
            message_id,
        );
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

    pub fn acknowledge(
        &self,
        sender_id: Uuid,
        sender_device_id: Uuid,
        recipient_id: Uuid,
        recipient_device_id: Uuid,
        message_id: Uuid,
    ) -> bool {
        self.entries
            .remove(&(
                sender_id,
                sender_device_id,
                recipient_id,
                recipient_device_id,
                message_id,
            ))
            .map(|(_, created_at)| created_at.elapsed() < self.ttl)
            .unwrap_or(false)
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
            sender_id,
            sender_device_id,
            recipient_id,
            recipient_device_id,
            message_id,
        ));
    }
}

#[cfg(test)]
mod tests {
    use super::{ConnectionManager, Deduplicator, DeliveryTracker};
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
        deduplicator
            .entries
            .insert((sender, message), Instant::now() - Duration::from_secs(2));

        assert!(deduplicator.claim(sender, message));
        assert!(!deduplicator.claim(sender, message));
    }

    #[test]
    fn connection_limit_and_delivery_are_scoped_to_device() {
        let manager = ConnectionManager::default();
        let identity = Uuid::new_v4();
        let device = Uuid::new_v4();
        let (sender, mut receiver) = mpsc::channel(1);

        assert!(manager.register(identity, device, Uuid::new_v4(), sender, 1));
        assert!(!manager.register(identity, device, Uuid::new_v4(), mpsc::channel(1).0, 1));
        assert_eq!(manager.deliver(identity, device, "packet"), 1);
        assert_eq!(receiver.try_recv().unwrap(), "packet");
    }

    #[test]
    fn delivery_acknowledgment_must_match_the_pending_route() {
        let tracker = DeliveryTracker::default();
        let sender = Uuid::new_v4();
        let sender_device = Uuid::new_v4();
        let recipient = Uuid::new_v4();
        let recipient_device = Uuid::new_v4();
        let message = Uuid::new_v4();

        assert!(tracker.record(sender, sender_device, recipient, recipient_device, message));
        assert!(!tracker.acknowledge(
            sender,
            sender_device,
            Uuid::new_v4(),
            recipient_device,
            message
        ));
        assert!(tracker.acknowledge(sender, sender_device, recipient, recipient_device, message));
        assert!(!tracker.acknowledge(sender, sender_device, recipient, recipient_device, message));
    }
}
