use jsonwebtoken::{Algorithm, DecodingKey, Header, Validation, decode, decode_header};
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
    typ: String,
    permissions: Vec<String>,
    exp: u64,
    iat: u64,
}

#[derive(Clone, Debug)]
pub struct Principal {
    pub identity_id: Uuid,
    pub device_id: Uuid,
    pub can_send: bool,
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
        {
            return Err(AuthError::InvalidClaims);
        }

        Ok(Principal {
            identity_id: Uuid::parse_str(&claims.sub).map_err(|_| AuthError::InvalidClaims)?,
            device_id: Uuid::parse_str(&claims.device_id).map_err(|_| AuthError::InvalidClaims)?,
            can_send: claims
                .permissions
                .iter()
                .any(|permission| permission == "realtime:send"),
        })
    }
}
