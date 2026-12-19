use rsa::{RsaPublicKey, pkcs8::DecodePublicKey, traits::PublicKeyParts};
use std::{
    env,
    ffi::OsString,
    fs,
    path::{Path, PathBuf},
    str::FromStr,
};
use thiserror::Error;

pub const MINIMUM_RSA_BITS: usize = 2048;
pub const DEFAULT_MAX_MESSAGE_BYTES: usize = 14 * 1024 * 1024;
pub const DEFAULT_MAX_FILE_SIZE_BYTES: u64 = 3 * 1024 * 1024 * 1024;
pub const DEFAULT_FILE_CHUNK_SIZE_BYTES: u32 = 256 * 1024;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum MessagePersistenceMode {
    None,
    Ram,
}

impl MessagePersistenceMode {
    fn from_env() -> Result<Self, SettingsError> {
        match env::var("REALTIME_MESSAGE_PERSISTENCE_MODE")
            .unwrap_or_else(|_| "NONE".to_owned())
            .to_ascii_uppercase()
            .as_str()
        {
            "NONE" => Ok(Self::None),
            "RAM" => Ok(Self::Ram),
            "POSTGRESQL" => Err(SettingsError::Invalid(
                "REALTIME_MESSAGE_PERSISTENCE_MODE: POSTGRESQL is not implemented",
            )),
            _ => Err(SettingsError::Invalid("REALTIME_MESSAGE_PERSISTENCE_MODE")),
        }
    }
}

#[derive(Clone)]
pub struct Settings {
    pub bind_address: String,
    pub jwt_issuer: String,
    pub jwt_audience: String,
    pub jwt_key_id: String,
    pub jwt_public_key: Vec<u8>,
    pub admin_token: Option<String>,
    pub max_connections_per_device: usize,
    pub max_message_bytes: usize,
    pub max_file_size_bytes: u64,
    pub file_chunk_size_bytes: u32,
    pub max_active_file_transfers: usize,
    pub outbound_queue_capacity: usize,
    pub heartbeat_seconds: u64,
    pub heartbeat_timeout_seconds: u64,
    pub call_invitation_ttl_seconds: u64,
    pub call_active_lease_seconds: u64,
    pub call_recovery_grace_seconds: u64,
    pub call_cleanup_interval_seconds: u64,
    pub message_persistence_mode: MessagePersistenceMode,
    pub ram_message_ttl_seconds: u64,
    pub ram_max_messages_per_recipient: usize,
    pub ram_max_bytes_per_recipient: usize,
    pub ram_max_bytes_global: usize,
    pub ram_cleanup_interval_seconds: u64,
    pub notification_base_url: String,
    pub authorization_base_url: String,
    pub authorization_token: Option<String>,
}

#[derive(Clone, Debug)]
pub struct KeyPaths {
    pub public_key: PathBuf,
    pub private_key: Option<PathBuf>,
}

#[derive(Debug, Error)]
pub enum SettingsError {
    #[error("invalid value for environment variable {0}")]
    Invalid(&'static str),
    #[error("could not read the public key at {path}: {source}")]
    KeyFile {
        path: PathBuf,
        #[source]
        source: std::io::Error,
    },
    #[error("invalid RSA public key at {path}: {reason}")]
    InvalidPublicKey { path: PathBuf, reason: String },
}

impl Settings {
    pub fn from_env() -> Result<Self, SettingsError> {
        let key_paths = KeyPaths::from_env();
        let jwt_public_key = load_public_key(&key_paths.public_key)?;

        let settings = Self {
            bind_address: value("REALTIME_BIND_ADDRESS", "0.0.0.0:9020"),
            jwt_issuer: value("REALTIME_JWT_ISSUER", "quarkus-java-native"),
            jwt_audience: value("REALTIME_JWT_AUDIENCE", "jchat-realtime"),
            jwt_key_id: value("REALTIME_JWT_KEY_ID", "realtime-rsa-1"),
            jwt_public_key,
            admin_token: optional_admin_token()?,
            max_connections_per_device: number("REALTIME_MAX_CONNECTIONS_PER_DEVICE", 3)?,
            max_message_bytes: number("REALTIME_MAX_MESSAGE_BYTES", DEFAULT_MAX_MESSAGE_BYTES)?,
            max_file_size_bytes: number(
                "REALTIME_MAX_FILE_SIZE_BYTES",
                DEFAULT_MAX_FILE_SIZE_BYTES,
            )?,
            file_chunk_size_bytes: number(
                "REALTIME_FILE_CHUNK_SIZE_BYTES",
                DEFAULT_FILE_CHUNK_SIZE_BYTES,
            )?,
            max_active_file_transfers: number(
                "REALTIME_MAX_ACTIVE_FILE_TRANSFERS",
                crate::file_transfer::DEFAULT_MAX_ACTIVE_FILE_TRANSFERS,
            )?,
            outbound_queue_capacity: number("REALTIME_OUTBOUND_QUEUE_CAPACITY", 128)?,
            heartbeat_seconds: number("REALTIME_HEARTBEAT_SECONDS", 20)?,
            heartbeat_timeout_seconds: number("REALTIME_HEARTBEAT_TIMEOUT_SECONDS", 60)?,
            call_invitation_ttl_seconds: number(
                "REALTIME_CALL_INVITATION_TTL_SECONDS",
                crate::call_registry::DEFAULT_CALL_INVITATION_TTL_SECONDS,
            )?,
            call_active_lease_seconds: number(
                "REALTIME_CALL_ACTIVE_LEASE_SECONDS",
                crate::call_registry::DEFAULT_CALL_ACTIVE_LEASE_SECONDS,
            )?,
            call_recovery_grace_seconds: number(
                "REALTIME_CALL_RECOVERY_GRACE_SECONDS",
                crate::call_registry::DEFAULT_CALL_RECOVERY_GRACE_SECONDS,
            )?,
            call_cleanup_interval_seconds: number("REALTIME_CALL_CLEANUP_INTERVAL_SECONDS", 1)?,
            message_persistence_mode: MessagePersistenceMode::from_env()?,
            ram_message_ttl_seconds: number("REALTIME_RAM_MESSAGE_TTL_SECONDS", 86_400)?,
            ram_max_messages_per_recipient: number(
                "REALTIME_RAM_MAX_MESSAGES_PER_RECIPIENT",
                1_000,
            )?,
            ram_max_bytes_per_recipient: number(
                "REALTIME_RAM_MAX_BYTES_PER_RECIPIENT",
                16 * 1024 * 1024,
            )?,
            ram_max_bytes_global: number("REALTIME_RAM_MAX_BYTES_GLOBAL", 128 * 1024 * 1024)?,
            ram_cleanup_interval_seconds: number("REALTIME_RAM_CLEANUP_INTERVAL_SECONDS", 60)?,
            notification_base_url: value("REALTIME_NOTIFICATION_BASE_URL", "http://127.0.0.1:9016"),
            authorization_base_url: value(
                "REALTIME_AUTHORIZATION_BASE_URL",
                "http://127.0.0.1:9016",
            ),
            authorization_token: optional_admin_token()?,
        };
        if settings.max_connections_per_device == 0
            || settings.max_message_bytes == 0
            || settings.max_file_size_bytes == 0
            || settings.file_chunk_size_bytes == 0
            || settings.file_chunk_size_bytes as usize
                > crate::file_transfer::MAX_BINARY_CHUNK_BYTES
            || settings.max_active_file_transfers == 0
            || settings.outbound_queue_capacity == 0
            || settings.heartbeat_seconds == 0
            || settings.heartbeat_timeout_seconds <= settings.heartbeat_seconds
            || settings.call_invitation_ttl_seconds == 0
            || settings.call_invitation_ttl_seconds > 300
            || settings.call_active_lease_seconds <= settings.heartbeat_timeout_seconds
            || settings.call_recovery_grace_seconds == 0
            || settings.call_cleanup_interval_seconds == 0
            || settings.ram_message_ttl_seconds == 0
            || settings.ram_max_messages_per_recipient == 0
            || settings.ram_max_bytes_per_recipient == 0
            || settings.ram_max_bytes_global == 0
            || settings.ram_cleanup_interval_seconds == 0
            || settings.ram_max_bytes_per_recipient > settings.ram_max_bytes_global
        {
            return Err(SettingsError::Invalid("REALTIME_* limits"));
        }

        Ok(settings)
    }
}

fn optional_admin_token() -> Result<Option<String>, SettingsError> {
    let token = env::var("REALTIME_ADMIN_TOKEN")
        .ok()
        .filter(|value| !value.is_empty());
    if token
        .as_ref()
        .is_some_and(|value| value.len() < 32 || !value.bytes().all(|byte| byte.is_ascii_graphic()))
    {
        return Err(SettingsError::Invalid("REALTIME_ADMIN_TOKEN"));
    }
    Ok(token)
}

impl KeyPaths {
    pub fn from_env() -> Self {
        Self {
            public_key: public_key_path(env::var_os("REALTIME_JWT_PUBLIC_KEY_PATH")),
            private_key: private_key_path(env::var_os("REALTIME_JWT_PRIVATE_KEY_PATH")),
        }
    }
}

pub fn load_public_key(path: &Path) -> Result<Vec<u8>, SettingsError> {
    let bytes = fs::read(path).map_err(|source| SettingsError::KeyFile {
        path: path.to_path_buf(),
        source,
    })?;
    validate_public_key(path, &bytes)?;
    Ok(bytes)
}

pub fn validate_public_key(path: &Path, bytes: &[u8]) -> Result<(), SettingsError> {
    let pem = std::str::from_utf8(bytes).map_err(|_| SettingsError::InvalidPublicKey {
        path: path.to_path_buf(),
        reason: "el archivo no contiene texto PEM válido".to_owned(),
    })?;
    let key =
        RsaPublicKey::from_public_key_pem(pem).map_err(|_| SettingsError::InvalidPublicKey {
            path: path.to_path_buf(),
            reason: "se esperaba una clave pública RSA PEM X.509".to_owned(),
        })?;
    if key.n().bits() < MINIMUM_RSA_BITS {
        return Err(SettingsError::InvalidPublicKey {
            path: path.to_path_buf(),
            reason: format!(
                "la clave tiene {} bits; se requieren al menos {MINIMUM_RSA_BITS}",
                key.n().bits()
            ),
        });
    }
    Ok(())
}

fn public_key_path(value: Option<OsString>) -> PathBuf {
    value
        .filter(|path| !path.is_empty())
        .map(PathBuf::from)
        .unwrap_or_else(default_public_key_path)
}

fn private_key_path(value: Option<OsString>) -> Option<PathBuf> {
    value
        .filter(|path| !path.is_empty())
        .map(PathBuf::from)
        .or_else(default_private_key_path)
}

#[cfg(windows)]
fn default_private_key_path() -> Option<PathBuf> {
    env::var_os("LOCALAPPDATA").map(|directory| {
        PathBuf::from(directory)
            .join("JChat")
            .join("Realtime")
            .join("keys")
            .join("realtime-private.pem")
    })
}

#[cfg(not(windows))]
fn default_private_key_path() -> Option<PathBuf> {
    env::var_os("HOME").map(|directory| {
        PathBuf::from(directory)
            .join(".config")
            .join("jchat")
            .join("secrets")
            .join("realtime")
            .join("realtime-private.pem")
    })
}

#[cfg(windows)]
fn default_public_key_path() -> PathBuf {
    env::var_os("LOCALAPPDATA")
        .map(PathBuf::from)
        .unwrap_or_else(|| {
            env::var_os("HOME")
                .map(PathBuf::from)
                .unwrap_or_else(|| PathBuf::from("."))
                .join("AppData")
                .join("Local")
        })
        .join("JChat")
        .join("Realtime")
        .join("keys")
        .join("realtime-public.pem")
}

#[cfg(not(windows))]
fn default_public_key_path() -> PathBuf {
    env::var_os("HOME")
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from("."))
        .join(".config")
        .join("jchat")
        .join("secrets")
        .join("realtime")
        .join("realtime-public.pem")
}

fn value(name: &str, default: &str) -> String {
    env::var(name).unwrap_or_else(|_| default.to_owned())
}

fn number<T: FromStr>(name: &'static str, default: T) -> Result<T, SettingsError> {
    match env::var(name) {
        Ok(value) => value.parse().map_err(|_| SettingsError::Invalid(name)),
        Err(_) => Ok(default),
    }
}

#[cfg(test)]
mod tests {
    use super::{
        DEFAULT_MAX_FILE_SIZE_BYTES, DEFAULT_MAX_MESSAGE_BYTES, SettingsError, load_public_key,
        public_key_path, validate_public_key,
    };
    use rand::rngs::OsRng;
    use rsa::{
        RsaPrivateKey,
        pkcs8::{EncodePublicKey, LineEnding},
    };
    use std::{ffi::OsString, path::PathBuf, time::SystemTime};

    #[test]
    fn default_message_limit_fits_a_ten_mib_gif_and_base64_envelope() {
        let gif_payload_bytes = 10 * 1024 * 1024 + 128;
        let encoded_payload_chars = (gif_payload_bytes * 8 + 5) / 6;
        let raw_event = serde_json::json!({
            "type": "send",
            "message_id": uuid::Uuid::nil(),
            "conversation_id": "test",
            "recipient_identity_id": uuid::Uuid::nil(),
            "recipient_device_id": uuid::Uuid::nil(),
            "encrypted_payload": "A".repeat(encoded_payload_chars),
            "client_created_at": 1,
            "sender_sequence": 1
        })
        .to_string();

        assert!(encoded_payload_chars <= DEFAULT_MAX_MESSAGE_BYTES);
        assert!(raw_event.len() <= DEFAULT_MAX_MESSAGE_BYTES);
    }

    #[test]
    fn default_file_size_limit_is_three_gibibytes() {
        assert_eq!(DEFAULT_MAX_FILE_SIZE_BYTES, 3 * 1024 * 1024 * 1024);
    }

    #[test]
    fn uses_internal_public_key_path_when_no_override_is_provided() {
        assert!(public_key_path(None).ends_with("realtime-public.pem"));
        assert_eq!(
            public_key_path(None),
            public_key_path(Some(OsString::from("")))
        );
    }

    #[test]
    fn allows_overriding_the_public_key_path_without_config_files() {
        let override_path = PathBuf::from("C:\\keys\\realtime-public.pem");
        assert_eq!(
            public_key_path(Some(override_path.clone().into_os_string())),
            override_path
        );
    }

    #[test]
    fn validates_a_supported_rsa_public_pem() {
        let key = RsaPrivateKey::new(&mut OsRng, 2048).unwrap();
        let pem = key
            .to_public_key()
            .to_public_key_pem(LineEnding::LF)
            .unwrap();
        validate_public_key(Path::new("test-public.pem"), pem.as_bytes()).unwrap();
    }

    #[test]
    fn rejects_invalid_and_undersized_rsa_public_keys() {
        let path = PathBuf::from("invalid-public.pem");
        assert!(matches!(
            validate_public_key(&path, b"not pem"),
            Err(SettingsError::InvalidPublicKey { .. })
        ));

        let key = RsaPrivateKey::new(&mut OsRng, 1024).unwrap();
        let pem = key
            .to_public_key()
            .to_public_key_pem(LineEnding::LF)
            .unwrap();
        assert!(matches!(
            validate_public_key(&path, pem.as_bytes()),
            Err(SettingsError::InvalidPublicKey { .. })
        ));
    }

    #[test]
    fn reports_a_missing_public_key_file() {
        let path = std::env::temp_dir().join(format!(
            "jchat-realtime-missing-key-{}-{}.pem",
            std::process::id(),
            SystemTime::now()
                .duration_since(SystemTime::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        assert!(matches!(
            load_public_key(&path),
            Err(SettingsError::KeyFile { .. })
        ));
        assert!(!path.exists());
    }

    use std::path::Path;
}
