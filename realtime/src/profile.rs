use crate::auth::Principal;
use base64::{Engine, engine::general_purpose::URL_SAFE_NO_PAD};
use dashmap::DashMap;
use serde::{Deserialize, Serialize};
use std::time::{Duration, Instant};
use thiserror::Error;
use uuid::Uuid;

pub const MAX_AVATAR_BYTES: u64 = 512 * 1024;
const MAX_POLICY_RECIPIENTS: usize = 1_000;
const SYNC_REQUEST_TTL: Duration = Duration::from_secs(60);

#[derive(Clone, Debug, Deserialize, Serialize, PartialEq, Eq)]
pub struct ProfileAvatarManifest {
    pub identity_ref: String,
    pub avatar_version: u64,
    pub update_id: Uuid,
    pub previous_manifest_hash: String,
    pub status: String,
    pub image_sha256: String,
    pub image_size_bytes: u64,
    pub mime_type: String,
    pub updated_at: u64,
    pub signing_device_id: Uuid,
    pub signing_key_id: String,
}

impl ProfileAvatarManifest {
    pub fn canonical_bytes(&self) -> Vec<u8> {
        [
            "JCHAT_PROFILE_AVATAR_V1",
            &self.identity_ref,
            &self.avatar_version.to_string(),
            &self.update_id.to_string(),
            &self.previous_manifest_hash,
            &self.status,
            &self.image_sha256,
            &self.image_size_bytes.to_string(),
            &self.mime_type,
            &self.updated_at.to_string(),
            &self.signing_device_id.to_string(),
            &self.signing_key_id,
        ]
        .join("\n")
        .into_bytes()
    }

    pub fn hash(&self) -> String {
        digest_hex(
            [
                "JCHAT_PROFILE_AVATAR_V1",
                &self.identity_ref,
                &self.avatar_version.to_string(),
                &self.update_id.to_string(),
                &self.previous_manifest_hash,
                &self.status,
                &self.image_sha256,
                &self.image_size_bytes.to_string(),
                &self.mime_type,
                &self.updated_at.to_string(),
            ]
            .join("\n")
            .as_bytes(),
        )
    }

    fn validate(&self) -> Result<(), ProfileMetadataError> {
        if !valid_identity_ref(&self.identity_ref)
            || self.avatar_version == 0
            || self.signing_key_id.is_empty()
            || self.signing_key_id.len() > 64
            || !self.signing_key_id.starts_with("dk1:")
            || !valid_hash_or_empty(&self.previous_manifest_hash, true)
        {
            return Err(ProfileMetadataError::InvalidManifest);
        }
        match self.status.as_str() {
            "AVAILABLE"
                if self.image_size_bytes > 0
                    && self.image_size_bytes <= MAX_AVATAR_BYTES
                    && valid_hash_or_empty(&self.image_sha256, false)
                    && self.mime_type == "image/jpeg" =>
            {
                Ok(())
            }
            "REMOVED"
                if self.image_size_bytes == 0
                    && self.image_sha256.is_empty()
                    && self.mime_type.is_empty() =>
            {
                Ok(())
            }
            _ => Err(ProfileMetadataError::InvalidManifest),
        }
    }

    pub fn validate_image_bytes(&self, image: &[u8]) -> Result<(), ProfileMetadataError> {
        self.validate()?;
        if self.status != "AVAILABLE"
            || image.len() as u64 != self.image_size_bytes
            || self.image_size_bytes > MAX_AVATAR_BYTES
            || !image.starts_with(&[0xff, 0xd8, 0xff])
            || !image.ends_with(&[0xff, 0xd9])
            || digest_hex(image) != self.image_sha256
        {
            return Err(ProfileMetadataError::InvalidImage);
        }
        Ok(())
    }
}

#[derive(Clone, Debug, Deserialize, Serialize, PartialEq, Eq)]
pub struct ProfileAvatarPolicy {
    pub owner_identity_ref: String,
    pub policy_version: u64,
    pub previous_policy_hash: String,
    pub privacy_mode: String,
    pub recipient_identity_refs: Vec<String>,
    pub signing_device_id: Uuid,
    pub signing_key_id: String,
}

impl ProfileAvatarPolicy {
    pub fn canonical_bytes(&self) -> Vec<u8> {
        let mut fields = vec![
            "JCHAT_PROFILE_AVATAR_POLICY_V1".to_owned(),
            self.owner_identity_ref.clone(),
            self.policy_version.to_string(),
            self.previous_policy_hash.clone(),
            self.privacy_mode.clone(),
            self.signing_device_id.to_string(),
            self.signing_key_id.clone(),
        ];
        fields.extend(self.recipient_identity_refs.iter().cloned());
        fields.join("\n").into_bytes()
    }

    pub fn hash(&self) -> String {
        let mut fields = vec![
            "JCHAT_PROFILE_AVATAR_POLICY_V1".to_owned(),
            self.owner_identity_ref.clone(),
            self.policy_version.to_string(),
            self.previous_policy_hash.clone(),
            self.privacy_mode.clone(),
        ];
        fields.extend(self.recipient_identity_refs.iter().cloned());
        digest_hex(fields.join("\n").as_bytes())
    }

    fn validate(&self) -> Result<(), ProfileMetadataError> {
        if !valid_identity_ref(&self.owner_identity_ref)
            || self.policy_version == 0
            || !valid_hash_or_empty(&self.previous_policy_hash, true)
            || self.privacy_mode != "TLS_ONLY"
            || self.signing_key_id.is_empty()
            || self.signing_key_id.len() > 64
            || !self.signing_key_id.starts_with("dk1:")
            || self.recipient_identity_refs.len() > MAX_POLICY_RECIPIENTS
            || self
                .recipient_identity_refs
                .iter()
                .any(|identity_ref| !valid_identity_ref(identity_ref))
            || self
                .recipient_identity_refs
                .windows(2)
                .any(|pair| pair[0] >= pair[1])
        {
            return Err(ProfileMetadataError::InvalidPolicy);
        }
        Ok(())
    }
}

#[derive(Debug, Error, PartialEq, Eq)]
pub enum ProfileMetadataError {
    #[error("invalid profile avatar manifest")]
    InvalidManifest,
    #[error("invalid profile avatar policy")]
    InvalidPolicy,
    #[error("invalid profile avatar image payload")]
    InvalidImage,
    #[error("profile metadata signer does not match the authenticated device")]
    InvalidSigner,
    #[error("profile metadata signature is invalid")]
    InvalidSignature,
    #[error("profile metadata is stale or conflicts with the current version")]
    Conflict,
    #[error("profile metadata is not authorized")]
    Unauthorized,
    #[error("profile sync request is missing or expired")]
    MissingRequest,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum MetadataUpdate {
    Accepted { hash: String },
    Duplicate,
}

#[derive(Clone)]
struct PolicyState {
    policy: ProfileAvatarPolicy,
    hash: String,
    signature: String,
}

#[derive(Clone)]
struct ManifestState {
    version: u64,
    hash: String,
    manifest: ProfileAvatarManifest,
    signature: String,
}

#[derive(Clone)]
pub struct PendingProfileSync {
    pub owner_identity_ref: String,
    pub requester_identity_id: Uuid,
    pub requester_device_id: Uuid,
    pub requester_identity_ref: String,
    pub created_at: Instant,
}

#[derive(Default)]
pub struct ProfileMetadataRegistry {
    policies: DashMap<String, PolicyState>,
    manifests: DashMap<String, ManifestState>,
    sync_requests: DashMap<Uuid, PendingProfileSync>,
}

impl ProfileMetadataRegistry {
    pub fn accept_policy(
        &self,
        principal: &Principal,
        policy: ProfileAvatarPolicy,
        signature: &str,
    ) -> Result<MetadataUpdate, ProfileMetadataError> {
        policy.validate()?;
        verify_signer(
            principal,
            &policy.owner_identity_ref,
            policy.signing_device_id,
            &policy.signing_key_id,
        )?;
        verify_signature(principal, &policy.canonical_bytes(), signature)?;
        let hash = policy.hash();
        if let Some(current) = self
            .policies
            .get(&policy.owner_identity_ref)
            .map(|state| state.clone())
        {
            if policy.policy_version == current.policy.policy_version && hash == current.hash {
                self.policies.insert(
                    policy.owner_identity_ref.clone(),
                    PolicyState {
                        policy,
                        hash,
                        signature: signature.to_owned(),
                    },
                );
                return Ok(MetadataUpdate::Duplicate);
            }
            if policy.policy_version != current.policy.policy_version + 1
                || policy.previous_policy_hash != current.hash
            {
                return Err(ProfileMetadataError::Conflict);
            }
        }
        self.policies.insert(
            policy.owner_identity_ref.clone(),
            PolicyState {
                policy,
                hash: hash.clone(),
                signature: signature.to_owned(),
            },
        );
        Ok(MetadataUpdate::Accepted { hash })
    }

    pub fn accept_manifest(
        &self,
        principal: &Principal,
        manifest: ProfileAvatarManifest,
        signature: &str,
    ) -> Result<MetadataUpdate, ProfileMetadataError> {
        manifest.validate()?;
        verify_signer(
            principal,
            &manifest.identity_ref,
            manifest.signing_device_id,
            &manifest.signing_key_id,
        )?;
        verify_signature(principal, &manifest.canonical_bytes(), signature)?;
        if !self.policies.contains_key(&manifest.identity_ref) {
            return Err(ProfileMetadataError::Unauthorized);
        }
        let hash = manifest.hash();
        if let Some(current) = self
            .manifests
            .get(&manifest.identity_ref)
            .map(|state| state.clone())
        {
            if manifest.avatar_version == current.version && hash == current.hash {
                self.manifests.insert(
                    manifest.identity_ref.clone(),
                    ManifestState {
                        version: manifest.avatar_version,
                        hash,
                        manifest,
                        signature: signature.to_owned(),
                    },
                );
                return Ok(MetadataUpdate::Duplicate);
            }
            if manifest.avatar_version != current.version + 1
                || manifest.previous_manifest_hash != current.hash
            {
                return Err(ProfileMetadataError::Conflict);
            }
        }
        self.manifests.insert(
            manifest.identity_ref.clone(),
            ManifestState {
                version: manifest.avatar_version,
                hash: hash.clone(),
                manifest,
                signature: signature.to_owned(),
            },
        );
        Ok(MetadataUpdate::Accepted { hash })
    }

    pub fn authorized_recipients(&self, owner_identity_ref: &str) -> Vec<String> {
        self.policies
            .get(owner_identity_ref)
            .map(|state| state.policy.recipient_identity_refs.clone())
            .unwrap_or_default()
    }

    pub fn signed_policy(&self, owner_identity_ref: &str) -> Option<(ProfileAvatarPolicy, String)> {
        self.policies
            .get(owner_identity_ref)
            .map(|state| (state.policy.clone(), state.signature.clone()))
    }

    pub fn signed_manifest(
        &self,
        owner_identity_ref: &str,
    ) -> Option<(ProfileAvatarManifest, String)> {
        self.manifests
            .get(owner_identity_ref)
            .map(|state| (state.manifest.clone(), state.signature.clone()))
    }

    pub fn manifest_matches(&self, owner_identity_ref: &str, version: u64, hash: &str) -> bool {
        self.manifests
            .get(owner_identity_ref)
            .is_some_and(|state| state.version == version && state.hash == hash)
    }

    pub fn is_authorized(&self, owner_identity_ref: &str, recipient_identity_ref: &str) -> bool {
        self.policies.get(owner_identity_ref).is_some_and(|state| {
            state
                .policy
                .recipient_identity_refs
                .binary_search_by(|allowed| allowed.as_str().cmp(recipient_identity_ref))
                .is_ok()
        })
    }

    pub fn is_authorized_or_owner(
        &self,
        owner_identity_ref: &str,
        recipient_identity_ref: &str,
    ) -> bool {
        owner_identity_ref == recipient_identity_ref
            || self.is_authorized(owner_identity_ref, recipient_identity_ref)
    }

    pub fn add_sync_request(&self, request_id: Uuid, request: PendingProfileSync) -> bool {
        self.expire_sync_requests();
        if self.sync_requests.contains_key(&request_id) {
            return false;
        }
        self.sync_requests.insert(request_id, request);
        true
    }

    pub fn take_sync_request(&self, request_id: Uuid) -> Option<PendingProfileSync> {
        self.expire_sync_requests();
        self.sync_requests
            .remove(&request_id)
            .map(|(_, request)| request)
    }

    pub fn sync_request(&self, request_id: Uuid) -> Option<PendingProfileSync> {
        self.expire_sync_requests();
        self.sync_requests
            .get(&request_id)
            .map(|request| request.clone())
    }

    fn expire_sync_requests(&self) {
        self.sync_requests
            .retain(|_, request| request.created_at.elapsed() < SYNC_REQUEST_TTL);
    }
}

fn verify_signer(
    principal: &Principal,
    identity_ref: &str,
    device_id: Uuid,
    key_id: &str,
) -> Result<(), ProfileMetadataError> {
    if principal.identity_ref.as_deref() != Some(identity_ref)
        || principal.device_id != device_id
        || principal.device_signing_key_id.as_deref() != Some(key_id)
        || !principal.can_profile
    {
        return Err(ProfileMetadataError::InvalidSigner);
    }
    Ok(())
}

fn verify_signature(
    principal: &Principal,
    canonical: &[u8],
    signature: &str,
) -> Result<(), ProfileMetadataError> {
    let signature = URL_SAFE_NO_PAD
        .decode(signature)
        .map_err(|_| ProfileMetadataError::InvalidSignature)?;
    if principal.verify_device_signature(canonical, &signature) {
        Ok(())
    } else {
        Err(ProfileMetadataError::InvalidSignature)
    }
}

fn valid_identity_ref(value: &str) -> bool {
    value
        .strip_prefix("jchat:identity:v1:ed25519-sha256:")
        .is_some_and(|fingerprint| {
            fingerprint.len() == 43
                && fingerprint
                    .bytes()
                    .all(|byte| byte.is_ascii_alphanumeric() || byte == b'_' || byte == b'-')
        })
}

fn valid_hash_or_empty(value: &str, allow_empty: bool) -> bool {
    (allow_empty && value.is_empty())
        || (value.len() == 64
            && value
                .bytes()
                .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte)))
}

fn digest_hex(value: &[u8]) -> String {
    ring::digest::digest(&ring::digest::SHA256, value)
        .as_ref()
        .iter()
        .map(|byte| format!("{byte:02x}"))
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        connection::{ConnectionInfo, ConnectionManager},
        protocol::ServerEvent,
    };
    use base64::{Engine, engine::general_purpose::URL_SAFE_NO_PAD};
    use ring::rand::SystemRandom;
    use ring::signature::{Ed25519KeyPair, KeyPair};
    use tokio::sync::mpsc;

    fn owner() -> (Principal, Ed25519KeyPair) {
        owner_device(Uuid::from_u128(2), identity_ref('A'))
    }

    fn owner_device(device_id: Uuid, owner_identity_ref: String) -> (Principal, Ed25519KeyPair) {
        let pkcs8 = Ed25519KeyPair::generate_pkcs8(&SystemRandom::new()).unwrap();
        let key = Ed25519KeyPair::from_pkcs8(pkcs8.as_ref()).unwrap();
        let public_key = key.public_key().as_ref().to_vec();
        let mut key_id_input = b"JCHAT:DEVICE-KEY-ID:V1\0".to_vec();
        key_id_input.extend_from_slice(&public_key);
        let key_digest = ring::digest::digest(&ring::digest::SHA256, &key_id_input);
        let key_id = format!("dk1:{}", URL_SAFE_NO_PAD.encode(key_digest.as_ref()));
        (
            Principal {
                identity_id: Uuid::from_u128(1),
                device_id,
                device_signing_public_key: Some(public_key),
                device_signing_key_id: Some(key_id),
                user_id: None,
                username: None,
                identity_ref: Some(owner_identity_ref),
                device_name: None,
                session_id: None,
                platform: None,
                jti: None,
                can_send: true,
                can_profile: true,
            },
            key,
        )
    }

    fn identity_ref(character: char) -> String {
        format!(
            "jchat:identity:v1:ed25519-sha256:{}",
            character.to_string().repeat(43)
        )
    }

    fn sign(key: &Ed25519KeyPair, message: &[u8]) -> String {
        URL_SAFE_NO_PAD.encode(key.sign(message).as_ref())
    }

    fn policy(owner: &Principal, recipients: Vec<String>) -> ProfileAvatarPolicy {
        ProfileAvatarPolicy {
            owner_identity_ref: owner.identity_ref.clone().unwrap(),
            policy_version: 1,
            previous_policy_hash: String::new(),
            privacy_mode: "TLS_ONLY".to_owned(),
            recipient_identity_refs: recipients,
            signing_device_id: owner.device_id,
            signing_key_id: owner.device_signing_key_id.clone().unwrap(),
        }
    }

    fn manifest(owner: &Principal, previous: String, version: u64) -> ProfileAvatarManifest {
        ProfileAvatarManifest {
            identity_ref: owner.identity_ref.clone().unwrap(),
            avatar_version: version,
            update_id: Uuid::from_u128(version as u128),
            previous_manifest_hash: previous,
            status: "AVAILABLE".to_owned(),
            image_sha256: "a".repeat(64),
            image_size_bytes: 123,
            mime_type: "image/jpeg".to_owned(),
            updated_at: 1_700_000_000_000,
            signing_device_id: owner.device_id,
            signing_key_id: owner.device_signing_key_id.clone().unwrap(),
        }
    }

    #[test]
    fn accepts_signed_policy_and_manifest_and_detects_a_fork() {
        let (principal, key) = owner();
        let registry = ProfileMetadataRegistry::default();
        let policy = policy(&principal, vec![identity_ref('B')]);
        let policy_signature = sign(&key, &policy.canonical_bytes());
        assert!(matches!(
            registry.accept_policy(&principal, policy, &policy_signature),
            Ok(MetadataUpdate::Accepted { .. })
        ));

        let first = manifest(&principal, String::new(), 1);
        let first_signature = sign(&key, &first.canonical_bytes());
        let first_hash = first.hash();
        assert!(matches!(
            registry.accept_manifest(&principal, first, &first_signature),
            Ok(MetadataUpdate::Accepted { .. })
        ));

        let second = manifest(&principal, first_hash, 2);
        let second_signature = sign(&key, &second.canonical_bytes());
        assert!(
            registry
                .accept_manifest(&principal, second, &second_signature)
                .is_ok()
        );

        let fork = manifest(&principal, "b".repeat(64), 2);
        let fork_signature = sign(&key, &fork.canonical_bytes());
        assert_eq!(
            registry.accept_manifest(&principal, fork, &fork_signature),
            Err(ProfileMetadataError::Conflict)
        );
    }

    #[test]
    fn validates_transferred_image_bytes_against_the_signed_manifest() {
        let (principal, _) = owner();
        let image = vec![0xff, 0xd8, 0xff, 0x00, 0xff, 0xd9];
        let mut signed_manifest = manifest(&principal, String::new(), 1);
        signed_manifest.image_size_bytes = image.len() as u64;
        signed_manifest.image_sha256 = digest_hex(&image);

        assert!(signed_manifest.validate_image_bytes(&image).is_ok());

        let mut tampered = image.clone();
        tampered[3] = 0x01;
        assert_eq!(
            signed_manifest.validate_image_bytes(&tampered),
            Err(ProfileMetadataError::InvalidImage)
        );
        assert_eq!(
            signed_manifest.validate_image_bytes(b"not jpeg"),
            Err(ProfileMetadataError::InvalidImage)
        );
    }

    #[test]
    fn rejects_unsigned_or_unsorted_policy_grants() {
        let (principal, key) = owner();
        let registry = ProfileMetadataRegistry::default();
        let mut invalid = policy(&principal, vec![identity_ref('C'), identity_ref('B')]);
        let signature = sign(&key, &invalid.canonical_bytes());
        assert_eq!(
            registry.accept_policy(&principal, invalid.clone(), &signature),
            Err(ProfileMetadataError::InvalidPolicy)
        );

        invalid.recipient_identity_refs.sort();
        assert_eq!(
            registry.accept_policy(&principal, invalid.clone(), "invalid"),
            Err(ProfileMetadataError::InvalidSignature)
        );
    }

    #[tokio::test]
    async fn two_devices_publish_and_sync_signed_metadata_and_image_payload() {
        let recipient_identity_ref = identity_ref('B');
        let (first_device, first_key) = owner_device(Uuid::from_u128(2), identity_ref('A'));
        let (second_device, second_key) = owner_device(Uuid::from_u128(3), identity_ref('A'));
        let registry = ProfileMetadataRegistry::default();
        let connections = ConnectionManager::default();

        let mut policy_from_first = policy(&first_device, vec![recipient_identity_ref.clone()]);
        let first_policy_signature = sign(&first_key, &policy_from_first.canonical_bytes());
        registry
            .accept_policy(
                &first_device,
                policy_from_first.clone(),
                &first_policy_signature,
            )
            .unwrap();
        policy_from_first.signing_device_id = second_device.device_id;
        policy_from_first.signing_key_id = second_device.device_signing_key_id.clone().unwrap();
        let second_policy_signature = sign(&second_key, &policy_from_first.canonical_bytes());
        registry
            .accept_policy(
                &second_device,
                policy_from_first.clone(),
                &second_policy_signature,
            )
            .unwrap();

        let first_manifest = manifest(&first_device, String::new(), 1);
        let first_manifest_signature = sign(&first_key, &first_manifest.canonical_bytes());
        let first_hash = first_manifest.hash();
        registry
            .accept_manifest(&first_device, first_manifest, &first_manifest_signature)
            .unwrap();
        let image_bytes = vec![0xff, 0xd8, 0xff, 0x00, 0xff, 0xd9];
        let mut second_manifest = manifest(&second_device, first_hash.clone(), 2);
        second_manifest.image_sha256 = digest_hex(&image_bytes);
        second_manifest.image_size_bytes = image_bytes.len() as u64;
        let second_manifest_signature = sign(&second_key, &second_manifest.canonical_bytes());
        second_manifest.validate_image_bytes(&image_bytes).unwrap();
        registry
            .accept_manifest(
                &second_device,
                second_manifest.clone(),
                &second_manifest_signature,
            )
            .unwrap();

        let (recipient_one_tx, mut recipient_one_rx) = mpsc::channel(8);
        let (recipient_two_tx, mut recipient_two_rx) = mpsc::channel(8);
        connections.register(
            connection_info(
                Uuid::from_u128(10),
                Uuid::from_u128(11),
                recipient_identity_ref.clone(),
            ),
            recipient_one_tx,
            4,
        );
        connections.register(
            connection_info(
                Uuid::from_u128(10),
                Uuid::from_u128(12),
                recipient_identity_ref.clone(),
            ),
            recipient_two_tx,
            4,
        );

        let (policy, policy_signature) = registry.signed_policy(&identity_ref('A')).unwrap();
        let update = ServerEvent::ProfileAvatarUpdated {
            owner_identity_id: first_device.identity_id,
            owner_user_id: Some("42".to_owned()),
            manifest: second_manifest.clone(),
            signature: second_manifest_signature.clone(),
            policy,
            policy_signature,
        }
        .json();
        assert_eq!(
            connections.deliver_identity_ref(&recipient_identity_ref, &update),
            2
        );
        let received_one = recipient_one_rx.recv().await.unwrap();
        let received_two = recipient_two_rx.recv().await.unwrap();
        assert_eq!(received_one, received_two);
        assert!(received_one.contains("\"avatar_version\":2"));
        assert!(received_one.contains("\"image_size_bytes\":6"));
        assert!(!received_one.contains("image_bytes"));

        let (owner_one_tx, mut owner_one_rx) = mpsc::channel(8);
        let (owner_two_tx, mut owner_two_rx) = mpsc::channel(8);
        connections.register(
            connection_info(
                first_device.identity_id,
                first_device.device_id,
                identity_ref('A'),
            ),
            owner_one_tx,
            4,
        );
        connections.register(
            connection_info(
                second_device.identity_id,
                second_device.device_id,
                identity_ref('A'),
            ),
            owner_two_tx,
            4,
        );
        let request_id = Uuid::from_u128(99);
        let (requester_tx, mut requester_rx) = mpsc::channel(8);
        let requester_device_id = Uuid::from_u128(13);
        connections.register(
            connection_info(
                Uuid::from_u128(10),
                requester_device_id,
                recipient_identity_ref.clone(),
            ),
            requester_tx,
            4,
        );
        let request = ServerEvent::ProfileAvatarSyncRequest {
            request_id,
            requester_identity_ref: recipient_identity_ref.clone(),
            requester_identity_id: Uuid::from_u128(10),
            requester_device_id,
            known_version: 1,
            known_manifest_hash: first_hash,
        }
        .json();
        registry.add_sync_request(
            request_id,
            PendingProfileSync {
                owner_identity_ref: identity_ref('A'),
                requester_identity_id: Uuid::from_u128(10),
                requester_device_id,
                requester_identity_ref: recipient_identity_ref,
                created_at: Instant::now(),
            },
        );
        assert_eq!(
            connections.deliver_identity_ref(&identity_ref('A'), &request),
            2
        );
        assert!(
            owner_one_rx
                .recv()
                .await
                .unwrap()
                .contains("profile_avatar_sync_request")
        );
        assert!(
            owner_two_rx
                .recv()
                .await
                .unwrap()
                .contains("profile_avatar_sync_request")
        );

        let pending = registry.take_sync_request(request_id).unwrap();
        let (policy, policy_signature) = registry.signed_policy(&identity_ref('A')).unwrap();
        let state = ServerEvent::ProfileAvatarState {
            request_id,
            owner_identity_id: second_device.identity_id,
            owner_user_id: Some("42".to_owned()),
            manifest: second_manifest,
            signature: second_manifest_signature,
            policy,
            policy_signature,
            image_bytes: Some(URL_SAFE_NO_PAD.encode(&image_bytes)),
        }
        .json();
        assert_eq!(
            connections.deliver(
                pending.requester_identity_id,
                pending.requester_device_id,
                &state
            ),
            1
        );
        let response = requester_rx.recv().await.unwrap();
        assert!(response.contains("\"type\":\"profile_avatar_state\""));
        assert!(response.contains("\"image_bytes\""));
        let response_json: serde_json::Value = serde_json::from_str(&response).unwrap();
        let received_image = URL_SAFE_NO_PAD
            .decode(response_json["image_bytes"].as_str().unwrap())
            .unwrap();
        assert_eq!(received_image, image_bytes);
    }

    fn connection_info(identity_id: Uuid, device_id: Uuid, identity_ref: String) -> ConnectionInfo {
        ConnectionInfo {
            connection_id: Uuid::new_v4(),
            user_id: Some("42".to_owned()),
            username: Some("test".to_owned()),
            identity_id,
            identity_ref: Some(identity_ref),
            device_id,
            device_name: None,
            session_id: None,
            jti: None,
            platform: Some("ANDROID".to_owned()),
            connected_at: 1,
            last_activity_at: 1,
            state: "CONNECTED",
        }
    }
}
