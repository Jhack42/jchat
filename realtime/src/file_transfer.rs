use dashmap::DashMap;
use ring::digest::{SHA256, digest};
use std::{
    collections::HashMap,
    sync::{Arc, Mutex},
    time::{Duration, Instant},
};
use uuid::Uuid;

pub const BINARY_HEADER_BYTES: usize = 60;
pub const MAX_BINARY_CHUNK_BYTES: usize = 256 * 1024;
pub const DEFAULT_MAX_ACTIVE_FILE_TRANSFERS: usize = 4_096;
pub const FILE_TRANSFER_METADATA_TTL: Duration = Duration::from_secs(24 * 60 * 60);

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FileTransferMetadata {
    pub transfer_id: Uuid,
    pub conversation_id: String,
    pub recipient_identity_id: Uuid,
    pub recipient_device_id: Uuid,
    pub file_name: String,
    pub mime_type: String,
    pub file_size: u64,
    pub total_chunks: u32,
    pub chunk_size: u32,
    pub file_sha256: String,
    pub client_created_at: i64,
}

#[derive(Clone, Debug)]
pub struct ActiveTransfer {
    pub metadata: FileTransferMetadata,
    pub sender_identity_id: Uuid,
    pub sender_device_id: Uuid,
    pub accepted_receiver: Option<(Uuid, Uuid)>,
    pub in_flight_chunks: HashMap<u32, String>,
    last_activity: Instant,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TransferError {
    InvalidMetadata,
    Capacity,
    Conflict,
    Unknown,
    Unauthorized,
    InvalidChunk,
    WindowFull,
}

#[derive(Default)]
pub struct FileTransferRegistry {
    transfers: DashMap<Uuid, ActiveTransfer>,
    registration_lock: Mutex<()>,
}

impl FileTransferMetadata {
    pub fn validate(&self, max_file_size: u64, configured_chunk_size: u32) -> bool {
        if self.chunk_size == 0 {
            return false;
        }
        let expected_chunks = self.file_size / u64::from(self.chunk_size)
            + u64::from(self.file_size % u64::from(self.chunk_size) != 0);
        !self.conversation_id.trim().is_empty()
            && self.conversation_id.len() <= 200
            && !self.file_name.trim().is_empty()
            && self.file_name.len() <= 255
            && !self.file_name.chars().any(char::is_control)
            && !self.mime_type.trim().is_empty()
            && self.mime_type.len() <= 127
            && !self.mime_type.chars().any(char::is_control)
            && self.file_size <= max_file_size
            && self.chunk_size > 0
            && self.chunk_size <= MAX_BINARY_CHUNK_BYTES as u32
            && self.chunk_size == configured_chunk_size
            && expected_chunks <= u64::from(u32::MAX)
            && self.total_chunks == expected_chunks as u32
            && is_lower_sha256(&self.file_sha256)
    }
}

impl FileTransferRegistry {
    fn cleanup_expired(&self) {
        self.transfers
            .retain(|_, transfer| transfer.last_activity.elapsed() < FILE_TRANSFER_METADATA_TTL);
    }

    pub fn register(
        &self,
        metadata: FileTransferMetadata,
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
        max_transfers: usize,
    ) -> Result<(), TransferError> {
        let _registration = self
            .registration_lock
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        self.cleanup_expired();
        if let Some(mut active) = self.transfers.get_mut(&metadata.transfer_id) {
            active.last_activity = Instant::now();
            return if active.sender_identity_id == sender_identity_id
                && active.sender_device_id == sender_device_id
                && active.metadata == metadata
            {
                Ok(())
            } else {
                Err(TransferError::Conflict)
            };
        }
        if self.transfers.len() >= max_transfers {
            return Err(TransferError::Capacity);
        }
        self.transfers.insert(
            metadata.transfer_id,
            ActiveTransfer {
                metadata,
                sender_identity_id,
                sender_device_id,
                accepted_receiver: None,
                in_flight_chunks: HashMap::new(),
                last_activity: Instant::now(),
            },
        );
        Ok(())
    }

    pub fn get(&self, transfer_id: Uuid) -> Option<ActiveTransfer> {
        self.cleanup_expired();
        self.transfers.get_mut(&transfer_id).map(|mut entry| {
            entry.last_activity = Instant::now();
            entry.clone()
        })
    }

    pub fn accept(
        &self,
        transfer_id: Uuid,
        receiver_identity_id: Uuid,
        receiver_device_id: Uuid,
    ) -> Result<ActiveTransfer, TransferError> {
        self.cleanup_expired();
        let mut transfer = self
            .transfers
            .get_mut(&transfer_id)
            .ok_or(TransferError::Unknown)?;
        transfer.last_activity = Instant::now();
        if transfer.metadata.recipient_identity_id != receiver_identity_id
            || transfer.metadata.recipient_device_id != receiver_device_id
        {
            return Err(TransferError::Unauthorized);
        }
        match transfer.accepted_receiver {
            Some(receiver) if receiver != (receiver_identity_id, receiver_device_id) => {
                Err(TransferError::Unauthorized)
            }
            _ => {
                transfer.accepted_receiver = Some((receiver_identity_id, receiver_device_id));
                transfer.in_flight_chunks.clear();
                Ok(transfer.clone())
            }
        }
    }

    pub fn authorize_receiver(
        &self,
        transfer_id: Uuid,
        receiver_identity_id: Uuid,
        receiver_device_id: Uuid,
    ) -> Result<ActiveTransfer, TransferError> {
        self.cleanup_expired();
        let mut transfer = self
            .transfers
            .get_mut(&transfer_id)
            .ok_or(TransferError::Unknown)?;
        transfer.last_activity = Instant::now();
        if transfer.accepted_receiver != Some((receiver_identity_id, receiver_device_id)) {
            return Err(TransferError::Unauthorized);
        }
        Ok(transfer.clone())
    }

    pub fn remove_receiver_transfer(
        &self,
        transfer_id: Uuid,
        receiver_identity_id: Uuid,
        receiver_device_id: Uuid,
    ) -> Result<ActiveTransfer, TransferError> {
        self.cleanup_expired();
        if !self.transfers.contains_key(&transfer_id) {
            return Err(TransferError::Unknown);
        }
        self.transfers
            .remove_if(&transfer_id, |_, transfer| {
                transfer.metadata.recipient_identity_id == receiver_identity_id
                    && transfer.metadata.recipient_device_id == receiver_device_id
                    && (transfer.accepted_receiver.is_none()
                        || transfer.accepted_receiver
                            == Some((receiver_identity_id, receiver_device_id)))
            })
            .map(|(_, transfer)| transfer)
            .ok_or(TransferError::Unauthorized)
    }

    pub fn remove_sender_transfer(
        &self,
        transfer_id: Uuid,
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
    ) -> Result<ActiveTransfer, TransferError> {
        self.cleanup_expired();
        if !self.transfers.contains_key(&transfer_id) {
            return Err(TransferError::Unknown);
        }
        self.transfers
            .remove_if(&transfer_id, |_, transfer| {
                transfer.sender_identity_id == sender_identity_id
                    && transfer.sender_device_id == sender_device_id
            })
            .map(|(_, transfer)| transfer)
            .ok_or(TransferError::Unauthorized)
    }

    pub fn reserve_chunk(
        &self,
        transfer_id: Uuid,
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
        chunk_index: u32,
        chunk_sha256: &str,
    ) -> Result<bool, TransferError> {
        self.cleanup_expired();
        let mut transfer = self
            .transfers
            .get_mut(&transfer_id)
            .ok_or(TransferError::Unknown)?;
        transfer.last_activity = Instant::now();
        if transfer.sender_identity_id != sender_identity_id
            || transfer.sender_device_id != sender_device_id
            || transfer.accepted_receiver.is_none()
        {
            return Err(TransferError::Unauthorized);
        }
        if chunk_index >= transfer.metadata.total_chunks {
            return Err(TransferError::InvalidChunk);
        }
        if transfer.in_flight_chunks.contains_key(&chunk_index) {
            return Err(TransferError::InvalidChunk);
        }
        if transfer.in_flight_chunks.len() >= 4 {
            return Err(TransferError::WindowFull);
        }
        transfer
            .in_flight_chunks
            .insert(chunk_index, chunk_sha256.to_owned());
        Ok(true)
    }

    pub fn release_chunk(
        &self,
        transfer_id: Uuid,
        sender_identity_id: Uuid,
        sender_device_id: Uuid,
        chunk_index: u32,
    ) {
        self.cleanup_expired();
        if let Some(mut transfer) = self.transfers.get_mut(&transfer_id) {
            transfer.last_activity = Instant::now();
            if transfer.sender_identity_id == sender_identity_id
                && transfer.sender_device_id == sender_device_id
            {
                transfer.in_flight_chunks.remove(&chunk_index);
            }
        }
    }

    pub fn acknowledge_chunk(
        &self,
        transfer_id: Uuid,
        receiver_identity_id: Uuid,
        receiver_device_id: Uuid,
        chunk_index: u32,
        chunk_sha256: &str,
    ) -> Result<ActiveTransfer, TransferError> {
        self.cleanup_expired();
        let mut transfer = self
            .transfers
            .get_mut(&transfer_id)
            .ok_or(TransferError::Unknown)?;
        transfer.last_activity = Instant::now();
        if transfer.accepted_receiver != Some((receiver_identity_id, receiver_device_id)) {
            return Err(TransferError::Unauthorized);
        }
        if transfer
            .in_flight_chunks
            .get(&chunk_index)
            .is_none_or(|expected_hash| expected_hash != chunk_sha256)
        {
            return Err(TransferError::InvalidChunk);
        }
        transfer.in_flight_chunks.remove(&chunk_index);
        Ok(transfer.clone())
    }

    pub fn len(&self) -> usize {
        self.cleanup_expired();
        self.transfers.len()
    }
}

pub struct BinaryChunk<'a> {
    pub transfer_id: Uuid,
    pub chunk_index: u32,
    pub payload_size: u32,
    pub sha256: &'a [u8],
    pub payload: &'a [u8],
}

impl<'a> BinaryChunk<'a> {
    pub fn parse(frame: &'a [u8]) -> Result<Self, TransferError> {
        if frame.len() < BINARY_HEADER_BYTES || &frame[..4] != b"JCF1" {
            return Err(TransferError::InvalidChunk);
        }
        let transfer_id = Uuid::from_bytes(
            frame[4..20]
                .try_into()
                .map_err(|_| TransferError::InvalidChunk)?,
        );
        let chunk_index = u32::from_be_bytes(
            frame[20..24]
                .try_into()
                .map_err(|_| TransferError::InvalidChunk)?,
        );
        let payload_size = u32::from_be_bytes(
            frame[24..28]
                .try_into()
                .map_err(|_| TransferError::InvalidChunk)?,
        );
        if payload_size as usize > MAX_BINARY_CHUNK_BYTES
            || frame.len() != BINARY_HEADER_BYTES + payload_size as usize
        {
            return Err(TransferError::InvalidChunk);
        }
        Ok(Self {
            transfer_id,
            chunk_index,
            payload_size,
            sha256: &frame[28..60],
            payload: &frame[BINARY_HEADER_BYTES..],
        })
    }

    pub fn validate(&self, metadata: &FileTransferMetadata) -> bool {
        if self.transfer_id != metadata.transfer_id
            || self.chunk_index >= metadata.total_chunks
            || self.payload_size == 0
        {
            return false;
        }
        let offset = u64::from(self.chunk_index) * u64::from(metadata.chunk_size);
        if offset >= metadata.file_size {
            return false;
        }
        let expected_size = (metadata.file_size - offset).min(u64::from(metadata.chunk_size));
        if u64::from(self.payload_size) != expected_size {
            return false;
        }
        let actual = digest(&SHA256, self.payload);
        actual.as_ref() == self.sha256
    }
}

pub fn is_lower_sha256(value: &str) -> bool {
    value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}

pub fn sha256_hex(bytes: &[u8]) -> String {
    let hash = digest(&SHA256, bytes);
    raw_sha256_hex(hash.as_ref())
}

pub fn raw_sha256_hex(hash: &[u8]) -> String {
    hash.iter().map(|byte| format!("{byte:02x}")).collect()
}

pub type SharedFileTransferRegistry = Arc<FileTransferRegistry>;

#[cfg(test)]
mod tests {
    use super::{
        BinaryChunk, FILE_TRANSFER_METADATA_TTL, FileTransferMetadata, FileTransferRegistry,
        TransferError, is_lower_sha256, sha256_hex,
    };
    use std::time::{Duration, Instant};
    use uuid::Uuid;

    fn metadata() -> FileTransferMetadata {
        FileTransferMetadata {
            transfer_id: Uuid::from_u128(1),
            conversation_id: "conversation".to_owned(),
            recipient_identity_id: Uuid::from_u128(2),
            recipient_device_id: Uuid::from_u128(3),
            file_name: "file.bin".to_owned(),
            mime_type: "application/octet-stream".to_owned(),
            file_size: 5,
            total_chunks: 2,
            chunk_size: 4,
            file_sha256: "a".repeat(64),
            client_created_at: 1_700_000_000_000,
        }
    }

    fn frame(transfer_id: Uuid, index: u32, payload: &[u8]) -> Vec<u8> {
        let mut frame = b"JCF1".to_vec();
        frame.extend_from_slice(transfer_id.as_bytes());
        frame.extend_from_slice(&index.to_be_bytes());
        frame.extend_from_slice(&(payload.len() as u32).to_be_bytes());
        frame.extend_from_slice(ring::digest::digest(&ring::digest::SHA256, payload).as_ref());
        frame.extend_from_slice(payload);
        frame
    }

    #[test]
    fn validates_metadata_bounds_and_exact_chunk_count() {
        let mut item = metadata();
        assert!(item.validate(10, 4));
        item.total_chunks = 1;
        assert!(!item.validate(10, 4));
        item.total_chunks = 2;
        item.file_size = 11;
        assert!(!item.validate(10, 4));
        item.file_size = 5;
        item.file_sha256 = "A".repeat(64);
        assert!(!item.validate(10, 4));
        assert!(!is_lower_sha256(&item.file_sha256));
    }

    #[test]
    fn parses_and_validates_chunk_frame_size_hash_and_index() {
        let item = metadata();
        let bytes = frame(item.transfer_id, 1, b"x");
        let parsed = BinaryChunk::parse(&bytes).unwrap();
        assert!(parsed.validate(&item));

        assert_eq!(
            BinaryChunk::parse(&bytes[..bytes.len() - 1]).err(),
            Some(TransferError::InvalidChunk)
        );
        let wrong_index = frame(item.transfer_id, 2, b"x");
        assert!(!BinaryChunk::parse(&wrong_index).unwrap().validate(&item));
        let wrong_size = frame(item.transfer_id, 0, b"x");
        assert!(!BinaryChunk::parse(&wrong_size).unwrap().validate(&item));
        let mut wrong_hash = frame(item.transfer_id, 1, b"x");
        wrong_hash[28] ^= 0xff;
        assert!(!BinaryChunk::parse(&wrong_hash).unwrap().validate(&item));
    }

    #[test]
    fn binds_acceptance_and_rejects_other_devices() {
        let registry = FileTransferRegistry::default();
        let sender = Uuid::from_u128(9);
        let device = Uuid::from_u128(10);
        let receiver = Uuid::from_u128(2);
        let receiver_device = Uuid::from_u128(3);
        let mut item = metadata();
        item.file_size = 21;
        item.total_chunks = 6;
        registry.register(item.clone(), sender, device, 1).unwrap();
        assert!(matches!(
            registry.accept(item.transfer_id, receiver, Uuid::new_v4()),
            Err(TransferError::Unauthorized)
        ));
        registry
            .accept(item.transfer_id, receiver, receiver_device)
            .unwrap();
        assert!(
            registry
                .authorize_receiver(item.transfer_id, receiver, receiver_device)
                .is_ok()
        );
        assert!(matches!(
            registry.authorize_receiver(item.transfer_id, receiver, Uuid::new_v4()),
            Err(TransferError::Unauthorized)
        ));
        for index in 0..4 {
            assert!(
                registry
                    .reserve_chunk(item.transfer_id, sender, device, index, &"a".repeat(64))
                    .unwrap()
            );
        }

        assert_eq!(
            registry.reserve_chunk(item.transfer_id, sender, device, 4, &"a".repeat(64)),
            Err(TransferError::WindowFull)
        );
        assert!(matches!(
            registry.acknowledge_chunk(
                item.transfer_id,
                receiver,
                receiver_device,
                0,
                &"b".repeat(64),
            ),
            Err(TransferError::InvalidChunk)
        ));
        registry
            .acknowledge_chunk(
                item.transfer_id,
                receiver,
                receiver_device,
                0,
                &"a".repeat(64),
            )
            .unwrap();
        assert!(
            registry
                .reserve_chunk(item.transfer_id, sender, device, 4, &"a".repeat(64))
                .unwrap()
        );
        assert_eq!(
            registry.reserve_chunk(item.transfer_id, sender, device, 5, &"a".repeat(64)),
            Err(TransferError::WindowFull)
        );
        assert_eq!(
            registry.register(item, Uuid::new_v4(), device, 1),
            Err(TransferError::Conflict)
        );
    }

    #[test]
    fn intended_recipient_can_reject_before_acceptance() {
        let registry = FileTransferRegistry::default();
        let sender = Uuid::from_u128(9);
        let sender_device = Uuid::from_u128(10);
        let recipient = Uuid::from_u128(2);
        let recipient_device = Uuid::from_u128(3);
        let item = metadata();
        registry
            .register(item.clone(), sender, sender_device, 1)
            .unwrap();

        assert!(matches!(
            registry.remove_receiver_transfer(item.transfer_id, recipient, Uuid::new_v4()),
            Err(TransferError::Unauthorized)
        ));
        assert!(
            registry
                .remove_receiver_transfer(item.transfer_id, recipient, recipient_device)
                .is_ok()
        );
        assert!(registry.get(item.transfer_id).is_none());
    }

    #[test]
    fn sender_can_cancel_only_its_own_transfer() {
        let registry = FileTransferRegistry::default();
        let sender = Uuid::from_u128(9);
        let sender_device = Uuid::from_u128(10);
        let item = metadata();
        let transfer_id = item.transfer_id;
        registry.register(item, sender, sender_device, 1).unwrap();

        assert!(matches!(
            registry.remove_sender_transfer(transfer_id, Uuid::new_v4(), sender_device),
            Err(TransferError::Unauthorized)
        ));
        assert!(registry.get(transfer_id).is_some());
        assert!(
            registry
                .remove_sender_transfer(transfer_id, sender, sender_device)
                .is_ok()
        );
        assert!(registry.get(transfer_id).is_none());
    }

    #[test]
    fn abandoned_transfer_metadata_expires_on_lookup_and_frees_capacity() {
        let registry = FileTransferRegistry::default();
        let item = metadata();
        let transfer_id = item.transfer_id;
        registry
            .register(item, Uuid::from_u128(9), Uuid::from_u128(10), 1)
            .unwrap();
        registry
            .transfers
            .get_mut(&transfer_id)
            .unwrap()
            .last_activity = Instant::now() - FILE_TRANSFER_METADATA_TTL - Duration::from_secs(1);

        assert!(registry.get(transfer_id).is_none());
        assert_eq!(registry.len(), 0);
    }

    #[test]
    fn computes_lowercase_sha256() {
        assert_eq!(
            sha256_hex(b"abc"),
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        );
    }
}
