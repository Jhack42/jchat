use std::sync::{Arc, Mutex};

use mls_rs::{
    client_builder::{self, WithCryptoProvider, WithGroupStateStorage, WithIdentityProvider},
    error::{IntoAnyError, MlsError},
    group::{CommitEffect, ReceivedMessage},
    identity::{
        basic::{BasicCredential, BasicIdentityProvider},
        SigningIdentity,
    },
    CipherSuite, CipherSuiteProvider, CryptoProvider, ExtensionList, MlsMessage,
};
use mls_rs_core::{
    crypto::{SignaturePublicKey, SignatureSecretKey},
    group::{EpochRecord as MlsEpochRecord, GroupState, GroupStateStorage as MlsGroupStateStorage},
};
use mls_rs_crypto_rustcrypto::RustCryptoProvider;
use zeroize::Zeroizing;

uniffi::setup_scaffolding!();

const CIPHER_SUITE: CipherSuite = CipherSuite::CURVE25519_AES128;

type PocConfig = WithIdentityProvider<
    BasicIdentityProvider,
    WithCryptoProvider<
        RustCryptoProvider,
        WithGroupStateStorage<RoomGroupStateStorage, client_builder::BaseConfig>,
    >,
>;

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum PocError {
    #[error("{0}")]
    Failure(String),
}

impl IntoAnyError for PocError {}

#[derive(Clone, uniffi::Record)]
pub struct SigningKeyPair {
    pub public_key: Vec<u8>,
    pub secret_key: Vec<u8>,
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct StoredEpoch {
    pub id: u64,
    pub data: Vec<u8>,
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct AddedMember {
    pub commit: Vec<u8>,
    pub welcome: Vec<u8>,
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct IncomingResult {
    pub plaintext: Option<Vec<u8>>,
    pub removed: bool,
}

#[uniffi::export(with_foreign)]
pub trait GroupStateStorage: Send + Sync + std::fmt::Debug {
    fn state(&self, group_id: Vec<u8>) -> Result<Option<Vec<u8>>, PocError>;
    fn epoch(&self, group_id: Vec<u8>, epoch_id: u64) -> Result<Option<Vec<u8>>, PocError>;
    fn write(
        &self,
        group_id: Vec<u8>,
        group_state: Vec<u8>,
        epoch_inserts: Vec<StoredEpoch>,
        epoch_updates: Vec<StoredEpoch>,
    ) -> Result<(), PocError>;
    fn max_epoch_id(&self, group_id: Vec<u8>) -> Result<Option<u64>, PocError>;
}

#[derive(Debug, Clone)]
struct RoomGroupStateStorage(Arc<dyn GroupStateStorage>);

impl From<Arc<dyn GroupStateStorage>> for RoomGroupStateStorage {
    fn from(storage: Arc<dyn GroupStateStorage>) -> Self {
        Self(storage)
    }
}

#[cfg_attr(not(mls_build_async), maybe_async::must_be_sync)]
impl MlsGroupStateStorage for RoomGroupStateStorage {
    type Error = PocError;

    fn state(&self, group_id: &[u8]) -> Result<Option<Zeroizing<Vec<u8>>>, Self::Error> {
        self.0
            .state(group_id.to_vec())
            .map(|state| state.map(Zeroizing::new))
    }

    fn epoch(
        &self,
        group_id: &[u8],
        epoch_id: u64,
    ) -> Result<Option<Zeroizing<Vec<u8>>>, Self::Error> {
        self.0
            .epoch(group_id.to_vec(), epoch_id)
            .map(|epoch| epoch.map(Zeroizing::new))
    }

    fn write(
        &mut self,
        state: GroupState,
        epoch_inserts: Vec<MlsEpochRecord>,
        epoch_updates: Vec<MlsEpochRecord>,
    ) -> Result<(), Self::Error> {
        self.0.write(
            state.id,
            state.data.to_vec(),
            epoch_inserts
                .into_iter()
                .map(|epoch| StoredEpoch {
                    id: epoch.id,
                    data: epoch.data.to_vec(),
                })
                .collect(),
            epoch_updates
                .into_iter()
                .map(|epoch| StoredEpoch {
                    id: epoch.id,
                    data: epoch.data.to_vec(),
                })
                .collect(),
        )
    }

    fn max_epoch_id(&self, group_id: &[u8]) -> Result<Option<u64>, Self::Error> {
        self.0.max_epoch_id(group_id.to_vec())
    }
}

#[uniffi::export]
pub fn generate_signing_key_pair() -> Result<SigningKeyPair, PocError> {
    let provider = RustCryptoProvider::with_enabled_cipher_suites(vec![CIPHER_SUITE]);
    let suite = provider
        .cipher_suite_provider(CIPHER_SUITE)
        .ok_or_else(|| PocError::Failure("MLS cipher suite is unavailable".into()))?;
    let (secret_key, public_key) = suite
        .signature_key_generate()
        .map_err(|error| PocError::Failure(error.into_any_error().to_string()))?;

    Ok(SigningKeyPair {
        public_key: public_key.to_vec(),
        secret_key: secret_key.as_bytes().to_vec(),
    })
}

#[derive(uniffi::Object)]
pub struct PocClient {
    inner: mls_rs::client::Client<PocConfig>,
}

#[uniffi::export]
impl PocClient {
    #[uniffi::constructor]
    pub fn new(
        identity: Vec<u8>,
        key_pair: SigningKeyPair,
        storage: Arc<dyn GroupStateStorage>,
    ) -> Self {
        let public_key = SignaturePublicKey::new(key_pair.public_key);
        let secret_key = SignatureSecretKey::new(key_pair.secret_key);
        let signing_identity =
            SigningIdentity::new(BasicCredential::new(identity).into_credential(), public_key);
        let crypto_provider = RustCryptoProvider::with_enabled_cipher_suites(vec![CIPHER_SUITE]);

        let inner = mls_rs::Client::builder()
            .crypto_provider(crypto_provider)
            .identity_provider(BasicIdentityProvider::new())
            .signing_identity(signing_identity, secret_key, CIPHER_SUITE)
            .group_state_storage(RoomGroupStateStorage::from(storage))
            .build();

        Self { inner }
    }

    pub fn generate_key_package(&self) -> Result<Vec<u8>, PocError> {
        self.inner
            .generate_key_package_message(Default::default(), Default::default(), None)
            .and_then(|message| message.to_bytes())
            .map_err(mls_error)
    }

    pub fn create_group(&self, group_id: Vec<u8>) -> Result<PocGroup, PocError> {
        let group = self
            .inner
            .create_group_with_id(group_id, ExtensionList::new(), Default::default(), None)
            .map_err(mls_error)?;
        Ok(PocGroup {
            inner: Arc::new(Mutex::new(group)),
        })
    }

    pub fn join_group(&self, welcome: Vec<u8>) -> Result<PocGroup, PocError> {
        let welcome = MlsMessage::from_bytes(&welcome).map_err(mls_error)?;
        let (group, _) = self
            .inner
            .join_group(None, &welcome, None)
            .map_err(mls_error)?;
        let group = PocGroup {
            inner: Arc::new(Mutex::new(group)),
        };
        group.write_to_storage()?;
        Ok(group)
    }

    pub fn load_group(&self, group_id: Vec<u8>) -> Result<PocGroup, PocError> {
        self.inner
            .load_group(&group_id)
            .map(|group| PocGroup {
                inner: Arc::new(Mutex::new(group)),
            })
            .map_err(mls_error)
    }
}

#[derive(uniffi::Object)]
pub struct PocGroup {
    inner: Arc<Mutex<mls_rs::Group<PocConfig>>>,
}

#[uniffi::export]
impl PocGroup {
    pub fn group_id(&self) -> Result<Vec<u8>, PocError> {
        self.inner
            .lock()
            .map(|group| group.group_id().to_vec())
            .map_err(|error| PocError::Failure(error.to_string()))
    }

    pub fn add_member(&self, key_package: Vec<u8>) -> Result<AddedMember, PocError> {
        let key_package = MlsMessage::from_bytes(&key_package).map_err(mls_error)?;
        let mut group = self
            .inner
            .lock()
            .map_err(|error| PocError::Failure(error.to_string()))?;
        let mut commit = group
            .commit_builder()
            .add_member(key_package)
            .map_err(mls_error)?
            .build()
            .map_err(mls_error)?;
        group.apply_pending_commit().map_err(mls_error)?;
        group.write_to_storage().map_err(mls_error)?;

        let welcome = commit
            .welcome_messages
            .pop()
            .ok_or_else(|| PocError::Failure("MLS add-member produced no Welcome".into()))?;
        Ok(AddedMember {
            commit: commit.commit_message.to_bytes().map_err(mls_error)?,
            welcome: welcome.to_bytes().map_err(mls_error)?,
        })
    }

    pub fn remove_member(&self, identity: Vec<u8>) -> Result<Vec<u8>, PocError> {
        let mut group = self
            .inner
            .lock()
            .map_err(|error| PocError::Failure(error.to_string()))?;
        let member = group.member_with_identity(&identity).map_err(mls_error)?;
        let commit = group
            .commit_builder()
            .remove_member(member.index)
            .map_err(mls_error)?
            .build()
            .map_err(mls_error)?;
        group.apply_pending_commit().map_err(mls_error)?;
        group.write_to_storage().map_err(mls_error)?;
        commit.commit_message.to_bytes().map_err(mls_error)
    }

    pub fn encrypt(&self, plaintext: Vec<u8>) -> Result<Vec<u8>, PocError> {
        self.inner
            .lock()
            .map_err(|error| PocError::Failure(error.to_string()))?
            .encrypt_application_message(&plaintext, Vec::new())
            .and_then(|message| message.to_bytes())
            .map_err(mls_error)
    }

    pub fn process(&self, message: Vec<u8>) -> Result<IncomingResult, PocError> {
        let message = MlsMessage::from_bytes(&message).map_err(mls_error)?;
        let mut group = self
            .inner
            .lock()
            .map_err(|error| PocError::Failure(error.to_string()))?;
        let received = group.process_incoming_message(message).map_err(mls_error)?;
        let result = match received {
            ReceivedMessage::ApplicationMessage(message) => IncomingResult {
                plaintext: Some(message.data().to_vec()),
                removed: false,
            },
            ReceivedMessage::Commit(message) => IncomingResult {
                plaintext: None,
                removed: matches!(message.effect, CommitEffect::Removed { .. }),
            },
            ReceivedMessage::Proposal(_)
            | ReceivedMessage::GroupInfo(_)
            | ReceivedMessage::Welcome
            | ReceivedMessage::KeyPackage(_) => IncomingResult {
                plaintext: None,
                removed: false,
            },
        };
        group.write_to_storage().map_err(mls_error)?;
        Ok(result)
    }

    pub fn write_to_storage(&self) -> Result<(), PocError> {
        self.inner
            .lock()
            .map_err(|error| PocError::Failure(error.to_string()))?
            .write_to_storage()
            .map_err(mls_error)
    }
}

fn mls_error(error: MlsError) -> PocError {
    PocError::Failure(error.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::HashMap;

    #[derive(Debug, Default)]
    struct MemoryStorage {
        groups: Mutex<HashMap<Vec<u8>, StoredGroupState>>,
    }

    #[derive(Debug, Default)]
    struct StoredGroupState {
        state: Vec<u8>,
        epochs: HashMap<u64, Vec<u8>>,
    }

    impl GroupStateStorage for MemoryStorage {
        fn state(&self, group_id: Vec<u8>) -> Result<Option<Vec<u8>>, PocError> {
            Ok(self
                .groups
                .lock()
                .map_err(|error| PocError::Failure(error.to_string()))?
                .get(&group_id)
                .map(|group| group.state.clone()))
        }

        fn epoch(&self, group_id: Vec<u8>, epoch_id: u64) -> Result<Option<Vec<u8>>, PocError> {
            Ok(self
                .groups
                .lock()
                .map_err(|error| PocError::Failure(error.to_string()))?
                .get(&group_id)
                .and_then(|group| group.epochs.get(&epoch_id).cloned()))
        }

        fn write(
            &self,
            group_id: Vec<u8>,
            group_state: Vec<u8>,
            epoch_inserts: Vec<StoredEpoch>,
            epoch_updates: Vec<StoredEpoch>,
        ) -> Result<(), PocError> {
            let mut groups = self
                .groups
                .lock()
                .map_err(|error| PocError::Failure(error.to_string()))?;
            let group = groups.entry(group_id).or_default();
            group.state = group_state;
            for epoch in epoch_inserts.into_iter().chain(epoch_updates) {
                group.epochs.insert(epoch.id, epoch.data);
            }
            Ok(())
        }

        fn max_epoch_id(&self, group_id: Vec<u8>) -> Result<Option<u64>, PocError> {
            Ok(self
                .groups
                .lock()
                .map_err(|error| PocError::Failure(error.to_string()))?
                .get(&group_id)
                .and_then(|group| group.epochs.keys().max().copied()))
        }
    }

    fn client(identity: &[u8], storage: Arc<dyn GroupStateStorage>) -> PocClient {
        PocClient::new(
            identity.to_vec(),
            generate_signing_key_pair().unwrap(),
            storage,
        )
    }

    #[test]
    fn clients_exchange_messages_reject_an_unjoined_device_and_remove_a_member() {
        let alice_storage = Arc::new(MemoryStorage::default());
        let bob_storage = Arc::new(MemoryStorage::default());
        let charlie_storage = Arc::new(MemoryStorage::default());
        let alice = client(b"alice-device", alice_storage.clone());
        let bob = client(b"bob-device", bob_storage.clone());
        let charlie = client(b"charlie-device", charlie_storage.clone());
        let group_id = b"jchat-mls-poc".to_vec();

        let alice_group = alice.create_group(group_id.clone()).unwrap();
        let charlie_key_package = charlie.generate_key_package().unwrap();
        let stranger_group = charlie.create_group(group_id).unwrap();
        alice_group.write_to_storage().unwrap();

        let bob_key_package = bob.generate_key_package().unwrap();
        let add_bob = alice_group.add_member(bob_key_package).unwrap();
        let bob_group = bob.join_group(add_bob.welcome).unwrap();
        let plaintext = b"hello from alice".to_vec();
        let ciphertext = alice_group.encrypt(plaintext.clone()).unwrap();

        assert!(stranger_group.process(ciphertext.clone()).is_err());
        assert_eq!(
            bob_group.process(ciphertext).unwrap().plaintext,
            Some(plaintext)
        );

        let add_charlie = alice_group.add_member(charlie_key_package).unwrap();
        bob_group.process(add_charlie.commit).unwrap();
        let charlie_group = charlie.join_group(add_charlie.welcome).unwrap();

        let commit = alice_group
            .remove_member(b"charlie-device".to_vec())
            .unwrap();
        bob_group.process(commit.clone()).unwrap();
        let removed = charlie_group.process(commit).unwrap();
        assert!(removed.removed);

        let post_removal_ciphertext = alice_group.encrypt(b"after removal".to_vec()).unwrap();
        assert!(charlie_group.process(post_removal_ciphertext).is_err());
    }

    #[test]
    fn group_state_can_be_loaded_by_a_recreated_client() {
        let alice_storage = Arc::new(MemoryStorage::default());
        let bob_storage = Arc::new(MemoryStorage::default());
        let alice_key_pair = generate_signing_key_pair().unwrap();
        let bob_key_pair = generate_signing_key_pair().unwrap();
        let alice = PocClient::new(
            b"alice-device".to_vec(),
            alice_key_pair.clone(),
            alice_storage.clone(),
        );
        let bob = PocClient::new(
            b"bob-device".to_vec(),
            bob_key_pair.clone(),
            bob_storage.clone(),
        );

        let group_id = b"persisted-group".to_vec();
        let alice_group = alice.create_group(group_id.clone()).unwrap();
        let added = alice_group
            .add_member(bob.generate_key_package().unwrap())
            .unwrap();
        let bob_group = bob.join_group(added.welcome).unwrap();
        let payload = b"survives client restart".to_vec();
        let ciphertext = alice_group.encrypt(payload.clone()).unwrap();

        drop(alice_group);
        drop(bob_group);
        drop(alice);
        drop(bob);

        let alice = PocClient::new(b"alice-device".to_vec(), alice_key_pair, alice_storage);
        let bob = PocClient::new(b"bob-device".to_vec(), bob_key_pair, bob_storage);
        let recovered_bob_group = bob.load_group(group_id).unwrap();
        assert_eq!(
            recovered_bob_group.process(ciphertext).unwrap().plaintext,
            Some(payload)
        );

        let recovered_alice_group = alice.load_group(b"persisted-group".to_vec()).unwrap();
        assert!(!recovered_alice_group
            .encrypt(b"still active".to_vec())
            .unwrap()
            .is_empty());
    }
}
