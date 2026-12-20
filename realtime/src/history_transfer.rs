use dashmap::DashMap;
use std::{
    collections::{HashMap, HashSet},
    time::{Duration, Instant},
};
use uuid::Uuid;

pub const HISTORY_TRANSFER_TTL: Duration = Duration::from_secs(15 * 60);
pub const MAX_ACTIVE_HISTORY_TRANSFERS: usize = 128;
pub const MAX_HISTORY_BLOCKS: u32 = 32_768;
pub const MAX_HISTORY_BLOCK_BYTES: usize = 256 * 1024;
const MAX_SNAPSHOT_CURSOR_BYTES: usize = 128;

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct HistoryTransfer {
    pub transfer_id: Uuid,
    pub snapshot_id: Uuid,
    pub snapshot_cutoff_cursor: String,
    pub total_blocks: u32,
    pub snapshot_hash: String,
    pub sender_identity_id: Uuid,
    pub sender_device_id: Uuid,
    pub recipient_identity_id: Uuid,
    pub recipient_device_id: Uuid,
    expires_at: Instant,
    block_hashes: HashMap<u32, String>,
    acknowledged_blocks: HashSet<u32>,
}

#[derive(Debug, Eq, PartialEq)]
pub enum HistoryTransferError {
    Capacity,
    Conflict,
    Unknown,
    Unauthorized,
    Invalid,
}

#[derive(Default)]
pub struct HistoryTransferRegistry {
    transfers: DashMap<Uuid, HistoryTransfer>,
}

impl HistoryTransferRegistry {
    #[allow(clippy::too_many_arguments)]
    pub fn register(
        &self,
        transfer_id: Uuid,
        snapshot_id: Uuid,
        snapshot_cutoff_cursor: String,
        total_blocks: u32,
        snapshot_hash: String,
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
    ) -> Result<HistoryTransfer, HistoryTransferError> {
        self.expire(Instant::now());
        if sender_identity_id != recipient_identity_id
            || sender_device_id == recipient_device_id
            || total_blocks == 0
            || total_blocks > MAX_HISTORY_BLOCKS
            || snapshot_cutoff_cursor.is_empty()
            || snapshot_cutoff_cursor.len() > MAX_SNAPSHOT_CURSOR_BYTES
            || !is_lower_sha256(&snapshot_hash)
        {
            return Err(HistoryTransferError::Invalid);
        }

        if let Some(existing) = self.transfers.get(&transfer_id) {
            if existing.snapshot_id == snapshot_id
                && existing.snapshot_cutoff_cursor == snapshot_cutoff_cursor
                && existing.total_blocks == total_blocks
                && existing.snapshot_hash == snapshot_hash
                && existing.sender_identity_id == sender_identity_id
                && existing.sender_device_id == sender_device_id
                && existing.recipient_identity_id == recipient_identity_id
                && existing.recipient_device_id == recipient_device_id
            {
                return Ok(existing.clone());
            }
            return Err(HistoryTransferError::Conflict);
        }
        if self.transfers.len() >= MAX_ACTIVE_HISTORY_TRANSFERS {
            return Err(HistoryTransferError::Capacity);
        }

        let transfer = HistoryTransfer {
            transfer_id,
            snapshot_id,
            snapshot_cutoff_cursor,
            total_blocks,
            snapshot_hash,
            sender_identity_id,
            sender_device_id,
            recipient_identity_id,
            recipient_device_id,
            expires_at: Instant::now() + HISTORY_TRANSFER_TTL,
            block_hashes: HashMap::new(),
            acknowledged_blocks: HashSet::new(),
        };
        self.transfers.insert(transfer_id, transfer.clone());
        Ok(transfer)
    }

    pub fn get(&self, transfer_id: Uuid) -> Option<HistoryTransfer> {
        let transfer = self.transfers.get(&transfer_id)?.clone();
        if transfer.expires_at <= Instant::now() {
            self.transfers.remove(&transfer_id);
            return None;
        }
        Some(transfer)
    }

    pub fn record_block(
        &self,
        transfer_id: Uuid,
        snapshot_id: Uuid,
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
        block_index: u32,
        block_hash: &str,
    ) -> Result<(), HistoryTransferError> {
        let mut transfer = self
            .transfers
            .get_mut(&transfer_id)
            .ok_or(HistoryTransferError::Unknown)?;
        if transfer.expires_at <= Instant::now() {
            drop(transfer);
            self.transfers.remove(&transfer_id);
            return Err(HistoryTransferError::Unknown);
        }
        if transfer.snapshot_id != snapshot_id
            || transfer.sender_identity_id != sender_identity_id
            || transfer.sender_device_id != sender_device_id
        {
            return Err(HistoryTransferError::Unauthorized);
        }
        if block_index >= transfer.total_blocks || !is_lower_sha256(block_hash) {
            return Err(HistoryTransferError::Invalid);
        }
        if let Some(existing_hash) = transfer.block_hashes.get(&block_index) {
            if existing_hash != block_hash {
                return Err(HistoryTransferError::Conflict);
            }
        } else {
            transfer
                .block_hashes
                .insert(block_index, block_hash.to_owned());
        }
        Ok(())
    }

    pub fn acknowledge_block(
        &self,
        transfer_id: Uuid,
        snapshot_id: Uuid,
        recipient_identity_id: Uuid,
        recipient_device_id: Uuid,
        block_index: u32,
        block_hash: &str,
    ) -> Result<HistoryTransfer, HistoryTransferError> {
        let mut transfer = self
            .transfers
            .get_mut(&transfer_id)
            .ok_or(HistoryTransferError::Unknown)?;
        if transfer.expires_at <= Instant::now() {
            drop(transfer);
            self.transfers.remove(&transfer_id);
            return Err(HistoryTransferError::Unknown);
        }
        if transfer.snapshot_id != snapshot_id
            || transfer.recipient_identity_id != recipient_identity_id
            || transfer.recipient_device_id != recipient_device_id
        {
            return Err(HistoryTransferError::Unauthorized);
        }
        if transfer.block_hashes.get(&block_index).map(String::as_str) != Some(block_hash) {
            return Err(HistoryTransferError::Invalid);
        }
        transfer.acknowledged_blocks.insert(block_index);
        Ok(transfer.clone())
    }

    pub fn is_complete(&self, transfer_id: Uuid) -> Result<HistoryTransfer, HistoryTransferError> {
        let transfer = self.get(transfer_id).ok_or(HistoryTransferError::Unknown)?;
        if transfer.acknowledged_blocks.len() != transfer.total_blocks as usize {
            return Err(HistoryTransferError::Invalid);
        }
        Ok(transfer)
    }

    pub fn remove(&self, transfer_id: Uuid) -> Option<HistoryTransfer> {
        self.transfers
            .remove(&transfer_id)
            .map(|(_, transfer)| transfer)
    }

    pub fn expire(&self, now: Instant) -> usize {
        let expired = self
            .transfers
            .iter()
            .filter(|entry| entry.expires_at <= now)
            .map(|entry| *entry.key())
            .collect::<Vec<_>>();
        for transfer_id in &expired {
            self.transfers.remove(transfer_id);
        }
        expired.len()
    }

    #[cfg(test)]
    pub fn len(&self) -> usize {
        self.transfers.len()
    }
}

pub fn is_lower_sha256(value: &str) -> bool {
    value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}

pub fn request_signing_bytes(
    transfer_id: Uuid,
    sender_identity_id: Uuid,
    sender_device_id: Uuid,
    recipient_identity_id: Uuid,
    recipient_device_id: Uuid,
) -> Vec<u8> {
    format!(
        "JCHAT_HISTORY_TRANSFER_REQUEST_V1\ntransfer_id={transfer_id}\nsender_identity_id={sender_identity_id}\nsender_device_id={sender_device_id}\nrecipient_identity_id={recipient_identity_id}\nrecipient_device_id={recipient_device_id}"
    ).into_bytes()
}

#[allow(clippy::too_many_arguments)]
pub fn start_signing_bytes(
    transfer_id: Uuid,
    snapshot_id: Uuid,
    snapshot_cutoff_cursor: &str,
    total_blocks: u32,
    snapshot_hash: &str,
    sender_identity_id: Uuid,
    sender_device_id: Uuid,
    recipient_identity_id: Uuid,
    recipient_device_id: Uuid,
) -> Vec<u8> {
    format!(
        "JCHAT_HISTORY_TRANSFER_START_V1\ntransfer_id={transfer_id}\nsnapshot_id={snapshot_id}\nsnapshot_cutoff_cursor={snapshot_cutoff_cursor}\ntotal_blocks={total_blocks}\nsnapshot_hash={snapshot_hash}\nsender_identity_id={sender_identity_id}\nsender_device_id={sender_device_id}\nrecipient_identity_id={recipient_identity_id}\nrecipient_device_id={recipient_device_id}"
    ).into_bytes()
}

pub fn block_signing_bytes(
    transfer_id: Uuid,
    snapshot_id: Uuid,
    block_id: &str,
    block_index: u32,
    total_blocks: u32,
    block_hash: &str,
) -> Vec<u8> {
    format!(
        "JCHAT_HISTORY_TRANSFER_BLOCK_V1\ntransfer_id={transfer_id}\nsnapshot_id={snapshot_id}\nblock_id={block_id}\nblock_index={block_index}\ntotal_blocks={total_blocks}\nblock_hash={block_hash}"
    ).into_bytes()
}

pub fn ack_signing_bytes(
    transfer_id: Uuid,
    snapshot_id: Uuid,
    block_id: &str,
    block_index: u32,
    block_hash: &str,
    recipient_identity_id: Uuid,
    recipient_device_id: Uuid,
) -> Vec<u8> {
    format!(
        "JCHAT_HISTORY_TRANSFER_ACK_V1\ntransfer_id={transfer_id}\nsnapshot_id={snapshot_id}\nblock_id={block_id}\nblock_index={block_index}\nblock_hash={block_hash}\nrecipient_identity_id={recipient_identity_id}\nrecipient_device_id={recipient_device_id}"
    ).into_bytes()
}

pub fn resume_signing_bytes(
    transfer_id: Uuid,
    snapshot_id: Uuid,
    received_blocks: &[u32],
    recipient_identity_id: Uuid,
    recipient_device_id: Uuid,
) -> Vec<u8> {
    let indexes = received_blocks
        .iter()
        .map(u32::to_string)
        .collect::<Vec<_>>()
        .join(",");
    format!(
        "JCHAT_HISTORY_TRANSFER_RESUME_V1\ntransfer_id={transfer_id}\nsnapshot_id={snapshot_id}\nreceived_blocks={indexes}\nrecipient_identity_id={recipient_identity_id}\nrecipient_device_id={recipient_device_id}"
    ).into_bytes()
}

pub fn cancel_signing_bytes(
    transfer_id: Uuid,
    reason: &str,
    sender_identity_id: Uuid,
    sender_device_id: Uuid,
    recipient_identity_id: Uuid,
    recipient_device_id: Uuid,
) -> Vec<u8> {
    format!(
        "JCHAT_HISTORY_TRANSFER_CANCEL_V1\ntransfer_id={transfer_id}\nreason={reason}\nsender_identity_id={sender_identity_id}\nsender_device_id={sender_device_id}\nrecipient_identity_id={recipient_identity_id}\nrecipient_device_id={recipient_device_id}"
    ).into_bytes()
}

pub fn complete_signing_bytes(
    transfer_id: Uuid,
    snapshot_id: Uuid,
    snapshot_hash: &str,
    recipient_identity_id: Uuid,
    recipient_device_id: Uuid,
) -> Vec<u8> {
    format!(
        "JCHAT_HISTORY_TRANSFER_COMPLETE_V1\ntransfer_id={transfer_id}\nsnapshot_id={snapshot_id}\nsnapshot_hash={snapshot_hash}\nrecipient_identity_id={recipient_identity_id}\nrecipient_device_id={recipient_device_id}"
    ).into_bytes()
}

#[cfg(test)]
mod tests {
    use super::{HistoryTransferError, HistoryTransferRegistry};
    use std::time::{Duration, Instant};
    use uuid::Uuid;

    fn register(registry: &HistoryTransferRegistry) -> Uuid {
        let transfer_id = Uuid::from_u128(10);
        registry
            .register(
                transfer_id,
                Uuid::from_u128(11),
                "cursor:0".to_owned(),
                1,
                "a".repeat(64),
                Uuid::from_u128(1),
                Uuid::from_u128(2),
                Uuid::from_u128(1),
                Uuid::from_u128(3),
            )
            .unwrap();
        transfer_id
    }

    #[test]
    fn retries_are_idempotent_and_acknowledgment_is_exact_device_bound() {
        let registry = HistoryTransferRegistry::default();
        let transfer_id = register(&registry);
        let hash = "b".repeat(64);
        assert_eq!(
            registry.record_block(
                transfer_id,
                Uuid::from_u128(11),
                Uuid::from_u128(1),
                Uuid::from_u128(2),
                0,
                &hash,
            ),
            Ok(())
        );
        assert_eq!(
            registry.record_block(
                transfer_id,
                Uuid::from_u128(11),
                Uuid::from_u128(1),
                Uuid::from_u128(2),
                0,
                &hash,
            ),
            Ok(())
        );
        assert_eq!(
            registry.acknowledge_block(
                transfer_id,
                Uuid::from_u128(11),
                Uuid::from_u128(1),
                Uuid::from_u128(4),
                0,
                &hash,
            ),
            Err(HistoryTransferError::Unauthorized)
        );
        registry
            .acknowledge_block(
                transfer_id,
                Uuid::from_u128(11),
                Uuid::from_u128(1),
                Uuid::from_u128(3),
                0,
                &hash,
            )
            .unwrap();
        assert!(registry.is_complete(transfer_id).is_ok());
    }

    #[test]
    fn expired_metadata_is_removed_without_retaining_block_payloads() {
        let registry = HistoryTransferRegistry::default();
        let transfer_id = register(&registry);
        let transfer = registry.get(transfer_id).unwrap();
        assert!(transfer.expires_at > Instant::now());
        assert_eq!(
            registry.expire(Instant::now() + Duration::from_secs(16 * 60)),
            1
        );
        assert_eq!(registry.len(), 0);
    }

    #[test]
    fn registration_rejects_cross_identity_and_inconsistent_ranges() {
        let registry = HistoryTransferRegistry::default();
        assert_eq!(
            registry.register(
                Uuid::new_v4(),
                Uuid::new_v4(),
                "cursor:0".to_owned(),
                0,
                "a".repeat(64),
                Uuid::from_u128(1),
                Uuid::from_u128(2),
                Uuid::from_u128(1),
                Uuid::from_u128(3),
            ),
            Err(HistoryTransferError::Invalid)
        );
    }
}
