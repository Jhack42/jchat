use base64::{Engine, engine::general_purpose::URL_SAFE_NO_PAD};
use jsonwebtoken::{Algorithm, DecodingKey, Header, Validation, decode, decode_header};
use ring::signature::{ED25519, UnparsedPublicKey};
use serde::Deserialize;
use std::time::{SystemTime, UNIX_EPOCH};
use thiserror::Error;
use uuid::Uuid;

#[derive(Debug, Error)]
pub enum AuthError {
    #[error("invalid bearer token")]
    InvalidToken,
    #[error("token is missing required realtime claims")]
    InvalidClaims,
}

#[derive(Clone)]
pub struct TokenValidator {
    key: DecodingKey,
    issuer: String,
    audience: String,
    key_id: String,
}

#[derive(Debug, Deserialize)]
struct Claims {
    iss: String,
    aud: String,
    sub: String,
    device_id: String,
    #[serde(default)]
    user_id: Option<String>,
    #[serde(default)]
    username: Option<String>,
    #[serde(default)]
    identity_ref: Option<String>,
    #[serde(default)]
    device_name: Option<String>,
    #[serde(default)]
    device_signing_public_key: Option<String>,
    #[serde(default)]
    session_id: Option<String>,
    #[serde(default)]
    platform: Option<String>,
    #[serde(default)]
    jti: Option<String>,
    typ: String,
    permissions: Vec<String>,
    exp: u64,
    iat: u64,
}

#[derive(Clone, Debug)]
pub struct Principal {
    pub identity_id: Uuid,
    pub device_id: Uuid,
    pub device_signing_public_key: Option<Vec<u8>>,
    pub device_signing_key_id: Option<String>,
    pub user_id: Option<String>,
    pub username: Option<String>,
    pub identity_ref: Option<String>,
    pub device_name: Option<String>,
    pub session_id: Option<String>,
    pub platform: Option<String>,
    pub jti: Option<String>,
    pub can_send: bool,
    pub can_profile: bool,
}

impl TokenValidator {
    pub fn new(
        public_key_pem: &[u8],
        issuer: String,
        audience: String,
        key_id: String,
    ) -> Result<Self, AuthError> {
        let key = DecodingKey::from_rsa_pem(public_key_pem).map_err(|_| AuthError::InvalidToken)?;
        Ok(Self {
            key,
            issuer,
            audience,
            key_id,
        })
    }

    pub fn validate(&self, token: &str) -> Result<Principal, AuthError> {
        let header: Header = decode_header(token).map_err(|_| AuthError::InvalidToken)?;
        if header.alg != Algorithm::RS256 || header.kid.as_deref() != Some(self.key_id.as_str()) {
            return Err(AuthError::InvalidToken);
        }

        let mut validation = Validation::new(Algorithm::RS256);
        validation.set_issuer(&[self.issuer.as_str()]);
        validation.set_audience(&[self.audience.as_str()]);
        validation.set_required_spec_claims(&["iss", "aud", "sub", "exp"]);
        validation.leeway = 5;
        let token_data =
            decode::<Claims>(token, &self.key, &validation).map_err(|_| AuthError::InvalidToken)?;
        let claims = token_data.claims;
        if claims
            .device_signing_public_key
            .as_ref()
            .is_some_and(|encoded| encoded.len() != 43)
        {
            return Err(AuthError::InvalidClaims);
        }
        let device_signing_public_key = claims
            .device_signing_public_key
            .as_deref()
            .map(|encoded| {
                URL_SAFE_NO_PAD
                    .decode(encoded)
                    .map_err(|_| AuthError::InvalidClaims)
            })
            .transpose()?;
        if device_signing_public_key
            .as_ref()
            .is_some_and(|public_key| public_key.len() != 32)
        {
            return Err(AuthError::InvalidClaims);
        }
        let now = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map_err(|_| AuthError::InvalidToken)?
            .as_secs();
        if claims.iss != self.issuer
            || claims.aud != self.audience
            || claims.typ != "access"
            || claims.iat > now.saturating_add(5)
            || claims.exp.saturating_add(5) < now
            || !claims
                .permissions
                .iter()
                .any(|permission| permission == "realtime:connect")
            || !valid_optional(&claims.user_id, 32, |value| {
                !value.is_empty() && value.bytes().all(|byte| byte.is_ascii_digit())
            })
            || !valid_optional(&claims.username, 100, |_| true)
            || !valid_optional(&claims.device_name, 120, |_| true)
            || !valid_optional(&claims.session_id, 128, |_| true)
            || !valid_optional(&claims.jti, 128, |_| true)
            || !valid_optional(&claims.platform, 20, |_| true)
            || !valid_optional(&claims.identity_ref, 80, |value| {
                value
                    .strip_prefix("jchat:identity:v1:ed25519-sha256:")
                    .is_some_and(|fingerprint| {
                        fingerprint.len() == 43
                            && fingerprint.bytes().all(|byte| {
                                byte.is_ascii_alphanumeric() || byte == b'_' || byte == b'-'
                            })
                    })
            })
        {
            return Err(AuthError::InvalidClaims);
        }

        Ok(Principal {
            identity_id: Uuid::parse_str(&claims.sub).map_err(|_| AuthError::InvalidClaims)?,
            device_id: Uuid::parse_str(&claims.device_id).map_err(|_| AuthError::InvalidClaims)?,
            device_signing_key_id: device_signing_public_key.as_deref().map(device_key_id),
            device_signing_public_key,
            user_id: claims.user_id,
            username: claims.username,
            identity_ref: claims.identity_ref,
            device_name: claims.device_name,
            session_id: claims.session_id,
            platform: claims.platform,
            jti: claims.jti,
            can_send: claims
                .permissions
                .iter()
                .any(|permission| permission == "realtime:send"),
            can_profile: claims
                .permissions
                .iter()
                .any(|permission| permission == "realtime:profile"),
        })
    }
}

impl Principal {
    pub fn verify_device_signature(&self, message: &[u8], signature: &[u8]) -> bool {
        self.device_signing_public_key
            .as_ref()
            .is_some_and(|public_key| {
                UnparsedPublicKey::new(&ED25519, public_key)
                    .verify(message, signature)
                    .is_ok()
            })
    }
}

fn device_key_id(public_key: &[u8]) -> String {
    let mut input = b"JCHAT:DEVICE-KEY-ID:V1\0".to_vec();
    input.extend_from_slice(public_key);
    let digest = ring::digest::digest(&ring::digest::SHA256, &input);
    format!("dk1:{}", URL_SAFE_NO_PAD.encode(digest.as_ref()))
}

fn valid_optional<F>(value: &Option<String>, max_length: usize, validate: F) -> bool
where
    F: FnOnce(&str) -> bool,
{
    value.as_ref().is_none_or(|value| {
        value.len() <= max_length && !value.chars().any(char::is_control) && validate(value)
    })
}
