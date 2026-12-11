use std::{env, fs, path::PathBuf, str::FromStr};
use thiserror::Error;

#[derive(Clone)]
pub struct Settings {
    pub bind_address: String,
    pub jwt_issuer: String,
    pub jwt_audience: String,
    pub jwt_key_id: String,
    pub jwt_public_key: Vec<u8>,
    pub max_connections_per_device: usize,
    pub max_message_bytes: usize,
    pub outbound_queue_capacity: usize,
    pub heartbeat_seconds: u64,
    pub heartbeat_timeout_seconds: u64,
}

#[derive(Debug, Error)]
pub enum SettingsError {
    #[error("missing required environment variable {0}")]
    Missing(&'static str),
    #[error("invalid value for environment variable {0}")]
    Invalid(&'static str),
    #[error("could not read JWT public key: {0}")]
    KeyFile(#[from] std::io::Error),
}

impl Settings {
    pub fn from_env() -> Result<Self, SettingsError> {
        let public_key_path = required_path("REALTIME_JWT_PUBLIC_KEY_PATH")?;
        let jwt_public_key = fs::read(public_key_path)?;
        if jwt_public_key.is_empty() {
            return Err(SettingsError::Invalid("REALTIME_JWT_PUBLIC_KEY_PATH"));
        }

        let settings = Self {
            bind_address: value("REALTIME_BIND_ADDRESS", "0.0.0.0:9020"),
            jwt_issuer: value("REALTIME_JWT_ISSUER", "quarkus-java-native"),
            jwt_audience: value("REALTIME_JWT_AUDIENCE", "jchat-realtime"),
            jwt_key_id: value("REALTIME_JWT_KEY_ID", "realtime-rsa-1"),
            jwt_public_key,
            max_connections_per_device: number("REALTIME_MAX_CONNECTIONS_PER_DEVICE", 3)?,
            max_message_bytes: number("REALTIME_MAX_MESSAGE_BYTES", 262_144)?,
            outbound_queue_capacity: number("REALTIME_OUTBOUND_QUEUE_CAPACITY", 128)?,
            heartbeat_seconds: number("REALTIME_HEARTBEAT_SECONDS", 20)?,
            heartbeat_timeout_seconds: number("REALTIME_HEARTBEAT_TIMEOUT_SECONDS", 60)?,
        };
        if settings.max_connections_per_device == 0
            || settings.max_message_bytes == 0
            || settings.outbound_queue_capacity == 0
            || settings.heartbeat_seconds == 0
            || settings.heartbeat_timeout_seconds <= settings.heartbeat_seconds
        {
            return Err(SettingsError::Invalid("REALTIME_* limits"));
        }
        Ok(settings)
    }
}

fn required_path(name: &'static str) -> Result<PathBuf, SettingsError> {
    env::var(name)
        .map(PathBuf::from)
        .map_err(|_| SettingsError::Missing(name))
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
