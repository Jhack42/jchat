use crate::config::{KeyPaths, MINIMUM_RSA_BITS};
use rand::rngs::OsRng;
use rsa::{
    RsaPrivateKey,
    pkcs8::{EncodePrivateKey, EncodePublicKey, LineEnding},
};
use std::{
    env, fs,
    fs::OpenOptions,
    io::{self, Write},
    path::{Path, PathBuf},
    time::{SystemTime, UNIX_EPOCH},
};
use thiserror::Error;

const RSA_KEY_BITS: usize = 3072;

#[derive(Debug, Error)]
pub enum KeyGenerationError {
    #[error("a private key path is not configured and no safe default is available")]
    PrivatePathUnavailable,
    #[error(
        "key files already exist (public: {public_exists}, private: {private_exists}); no files were changed"
    )]
    FilesExist {
        public_exists: bool,
        private_exists: bool,
    },
    #[error("the private key path must be outside the realtime project: {0}")]
    PrivateKeyInsideRepository(PathBuf),
    #[error("public and private key paths must be different")]
    ConflictingPaths,
    #[error("key path is not a regular file: {0}")]
    NotAFile(PathBuf),
    #[error("rotation requires an existing matching RSA public/private pair")]
    RotationRequiresMatchingPair,
    #[error("cannot restore key backup because the destination is occupied: {0}")]
    RestoreConflict(PathBuf),
    #[error("could not access {path}: {source}")]
    Io {
        path: PathBuf,
        #[source]
        source: io::Error,
    },
    #[error("RSA key generation failed: {0}")]
    Rsa(#[from] rsa::errors::Error),
    #[error("could not encode an RSA key as PEM: {0}")]
    Pem(String),
}

#[derive(Debug)]
pub struct GeneratedKeyPaths {
    pub public_key: PathBuf,
    pub private_key: PathBuf,
    pub backups: Vec<PathBuf>,
}

#[derive(Debug)]
struct Backup {
    original: PathBuf,
    backup: PathBuf,
}

pub fn recover_public_key(paths: &KeyPaths) -> Result<PathBuf, io::Error> {
    use rsa::{RsaPrivateKey, pkcs8::DecodePrivateKey, traits::PublicKeyParts};

    let private_path = paths.private_key.as_ref().ok_or_else(|| {
        io::Error::new(io::ErrorKind::InvalidInput, "la clave privada no está configurada")
    })?;
    if paths.public_key.exists() {
        return Ok(paths.public_key.clone());
    }

    let private_pem = fs::read_to_string(private_path).map_err(|source| io::Error::new(
        source.kind(),
        format!("no se pudo leer la clave privada {}: {source}", private_path.display()),
    ))?;
    let private_key = RsaPrivateKey::from_pkcs8_pem(&private_pem).map_err(|error| {
        io::Error::new(io::ErrorKind::InvalidData, format!("clave privada inválida: {error}"))
    })?;
    if private_key.n().bits() < MINIMUM_RSA_BITS {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            format!("la clave privada tiene menos de {MINIMUM_RSA_BITS} bits"),
        ));
    }

    let public_pem = private_key
        .to_public_key()
        .to_public_key_pem(LineEnding::LF)
        .map_err(|error| io::Error::new(io::ErrorKind::InvalidData, error.to_string()))?;
    if let Some(parent) = paths.public_key.parent() {
        fs::create_dir_all(parent)?;
    }
    write_public_file(&paths.public_key, public_pem.as_bytes()).map_err(|error| {
        io::Error::new(io::ErrorKind::Other, error.to_string())
    })?;
    Ok(paths.public_key.clone())
}

pub fn generate(paths: &KeyPaths, rotate: bool) -> Result<GeneratedKeyPaths, KeyGenerationError> {
    let private_key_path = paths
        .private_key
        .as_ref()
        .ok_or(KeyGenerationError::PrivatePathUnavailable)?;
    let public_key_path = absolute_path(&paths.public_key)?;
    let private_key_path = absolute_path(private_key_path)?;
    if public_key_path == private_key_path {
        return Err(KeyGenerationError::ConflictingPaths);
    }

    let public_parent = public_key_path
        .parent()
        .ok_or_else(|| KeyGenerationError::Io {
            path: public_key_path.clone(),
            source: io::Error::new(io::ErrorKind::InvalidInput, "public key path has no parent"),
        })?;
    let private_parent = private_key_path
        .parent()
        .ok_or_else(|| KeyGenerationError::Io {
            path: private_key_path.clone(),
            source: io::Error::new(
                io::ErrorKind::InvalidInput,
                "private key path has no parent",
            ),
        })?;
    ensure_private_path_outside_repository(&private_key_path)?;
    if rotate {
        verify_existing_pair(&public_key_path, &private_key_path)?;
    }
    let private_parent_existed = private_parent.exists();
    fs::create_dir_all(public_parent).map_err(|source| KeyGenerationError::Io {
        path: public_parent.to_path_buf(),
        source,
    })?;
    fs::create_dir_all(private_parent).map_err(|source| KeyGenerationError::Io {
        path: private_parent.to_path_buf(),
        source,
    })?;
    ensure_private_path_outside_repository(&private_key_path)?;
    if !private_parent_existed {
        secure_private_directory(private_parent)?;
    }

    let backups = backup_existing(&public_key_path, &private_key_path, rotate)?;
    if let Err(error) = write_key_pair(&public_key_path, &private_key_path) {
        restore_backups(&backups)?;
        return Err(error);
    }

    Ok(GeneratedKeyPaths {
        public_key: public_key_path,
        private_key: private_key_path,
        backups: backups.into_iter().map(|backup| backup.backup).collect(),
    })
}

fn verify_existing_pair(public_path: &Path, private_path: &Path) -> Result<(), KeyGenerationError> {
    use rsa::{
        RsaPublicKey,
        pkcs8::{DecodePrivateKey, DecodePublicKey},
        traits::PublicKeyParts,
    };

    for path in [public_path, private_path] {
        match fs::symlink_metadata(path) {
            Ok(metadata) if metadata.file_type().is_file() => {}
            Ok(_) => return Err(KeyGenerationError::NotAFile(path.to_path_buf())),
            Err(error) if error.kind() == io::ErrorKind::NotFound => {
                return Err(KeyGenerationError::RotationRequiresMatchingPair);
            }
            Err(source) => {
                return Err(KeyGenerationError::Io {
                    path: path.to_path_buf(),
                    source,
                });
            }
        }
    }

    let public_pem = fs::read_to_string(public_path).map_err(|source| KeyGenerationError::Io {
        path: public_path.to_path_buf(),
        source,
    })?;
    let private_pem =
        fs::read_to_string(private_path).map_err(|source| KeyGenerationError::Io {
            path: private_path.to_path_buf(),
            source,
        })?;
    let public_key = RsaPublicKey::from_public_key_pem(&public_pem)
        .map_err(|_| KeyGenerationError::RotationRequiresMatchingPair)?;
    let private_key = RsaPrivateKey::from_pkcs8_pem(&private_pem)
        .map_err(|_| KeyGenerationError::RotationRequiresMatchingPair)?;
    if public_key.n().bits() < MINIMUM_RSA_BITS || public_key != private_key.to_public_key() {
        return Err(KeyGenerationError::RotationRequiresMatchingPair);
    }
    Ok(())
}

fn write_key_pair(public_path: &Path, private_path: &Path) -> Result<(), KeyGenerationError> {
    let private_key = RsaPrivateKey::new(&mut OsRng, RSA_KEY_BITS)?;
    let private_pem = private_key
        .to_pkcs8_pem(LineEnding::LF)
        .map_err(|error| KeyGenerationError::Pem(error.to_string()))?;
    let public_pem = private_key
        .to_public_key()
        .to_public_key_pem(LineEnding::LF)
        .map_err(|error| KeyGenerationError::Pem(error.to_string()))?;

    write_private_file(private_path, private_pem.as_bytes())?;
    if let Err(error) = write_public_file(public_path, public_pem.as_bytes()) {
        let _ = fs::remove_file(private_path);
        return Err(error);
    }
    Ok(())
}

fn write_private_file(path: &Path, contents: &[u8]) -> Result<(), KeyGenerationError> {
    let mut options = OpenOptions::new();
    options.write(true).create_new(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        options.mode(0o600);
    }

    let mut file = options
        .open(path)
        .map_err(|source| KeyGenerationError::Io {
            path: path.to_path_buf(),
            source,
        })?;
    if let Err(source) = file.write_all(contents).and_then(|()| file.sync_all()) {
        drop(file);
        let _ = fs::remove_file(path);
        return Err(KeyGenerationError::Io {
            path: path.to_path_buf(),
            source,
        });
    }
    drop(file);

    #[cfg(windows)]
    if let Err(source) = restrict_windows_acl(path, false) {
        let _ = fs::remove_file(path);
        return Err(KeyGenerationError::Io {
            path: path.to_path_buf(),
            source,
        });
    }

    Ok(())
}

fn write_public_file(path: &Path, contents: &[u8]) -> Result<(), KeyGenerationError> {
    let mut file = OpenOptions::new()
        .write(true)
        .create_new(true)
        .open(path)
        .map_err(|source| KeyGenerationError::Io {
            path: path.to_path_buf(),
            source,
        })?;
    if let Err(source) = file.write_all(contents).and_then(|()| file.sync_all()) {
        drop(file);
        let _ = fs::remove_file(path);
        return Err(KeyGenerationError::Io {
            path: path.to_path_buf(),
            source,
        });
    }
    Ok(())
}

fn backup_existing(
    public_path: &Path,
    private_path: &Path,
    rotate: bool,
) -> Result<Vec<Backup>, KeyGenerationError> {
    let existing = [public_path, private_path]
        .into_iter()
        .filter_map(|path| match fs::symlink_metadata(path) {
            Ok(metadata) if metadata.file_type().is_file() => Some(Ok(path)),
            Ok(_) => Some(Err(KeyGenerationError::NotAFile(path.to_path_buf()))),
            Err(error) if error.kind() == io::ErrorKind::NotFound => None,
            Err(source) => Some(Err(KeyGenerationError::Io {
                path: path.to_path_buf(),
                source,
            })),
        })
        .collect::<Result<Vec<_>, _>>()?;
    if !existing.is_empty() && !rotate {
        return Err(KeyGenerationError::FilesExist {
            public_exists: public_path.exists(),
            private_exists: private_path.exists(),
        });
    }

    let mut backups: Vec<Backup> = Vec::new();
    for path in existing {
        let backup = backup_path(path);
        if let Err(source) = fs::rename(path, &backup) {
            restore_backups(&backups)?;
            return Err(KeyGenerationError::Io {
                path: path.to_path_buf(),
                source,
            });
        }
        backups.push(Backup {
            original: path.to_path_buf(),
            backup,
        });
    }
    Ok(backups)
}

fn backup_path(path: &Path) -> PathBuf {
    let timestamp = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| duration.as_millis())
        .unwrap_or_default();
    let file_name = path
        .file_name()
        .unwrap_or_default()
        .to_string_lossy()
        .into_owned();
    let parent = path.parent().unwrap_or_else(|| Path::new("."));
    let mut suffix = 0u32;
    loop {
        let suffix_text = if suffix == 0 {
            format!(".backup-{timestamp}")
        } else {
            format!(".backup-{timestamp}-{suffix}")
        };
        let candidate = parent.join(format!("{file_name}{suffix_text}"));
        if !candidate.exists() {
            return candidate;
        }
        suffix += 1;
    }
}

fn restore_backups(backups: &[Backup]) -> Result<(), KeyGenerationError> {
    for backup in backups.iter().rev() {
        if backup.original.exists() {
            return Err(KeyGenerationError::RestoreConflict(backup.original.clone()));
        }
        fs::rename(&backup.backup, &backup.original).map_err(|source| KeyGenerationError::Io {
            path: backup.backup.clone(),
            source,
        })?;
    }
    Ok(())
}

fn absolute_path(path: &Path) -> Result<PathBuf, KeyGenerationError> {
    if path.is_absolute() {
        Ok(path.to_path_buf())
    } else {
        env::current_dir()
            .map(|directory| directory.join(path))
            .map_err(|source| KeyGenerationError::Io {
                path: path.to_path_buf(),
                source,
            })
    }
}

fn ensure_private_path_outside_repository(path: &Path) -> Result<(), KeyGenerationError> {
    let project_directory = Path::new(env!("CARGO_MANIFEST_DIR"))
        .canonicalize()
        .map_err(|source| KeyGenerationError::Io {
            path: PathBuf::from(env!("CARGO_MANIFEST_DIR")),
            source,
        })?;
    let lexical_path = absolute_path(path)?;
    let mut existing_parent = lexical_path.parent().unwrap_or_else(|| Path::new("."));
    while !existing_parent.exists() {
        existing_parent = existing_parent
            .parent()
            .ok_or_else(|| KeyGenerationError::Io {
                path: existing_parent.to_path_buf(),
                source: io::Error::new(
                    io::ErrorKind::NotFound,
                    "could not resolve parent directory for private key",
                ),
            })?;
    }
    let canonical_parent =
        existing_parent
            .canonicalize()
            .map_err(|source| KeyGenerationError::Io {
                path: existing_parent.to_path_buf(),
                source,
            })?;
    if lexical_path.starts_with(&project_directory)
        || canonical_parent.starts_with(&project_directory)
    {
        return Err(KeyGenerationError::PrivateKeyInsideRepository(lexical_path));
    }
    Ok(())
}

fn secure_private_directory(path: &Path) -> Result<(), KeyGenerationError> {
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        fs::set_permissions(path, fs::Permissions::from_mode(0o700)).map_err(|source| {
            KeyGenerationError::Io {
                path: path.to_path_buf(),
                source,
            }
        })?;
    }
    #[cfg(windows)]
    restrict_windows_acl(path, true).map_err(|source| KeyGenerationError::Io {
        path: path.to_path_buf(),
        source,
    })?;
    Ok(())
}

#[cfg(windows)]
fn restrict_windows_acl(path: &Path, directory: bool) -> io::Result<()> {
    use std::process::Command;

    let identity = Command::new("whoami").output()?;
    if !identity.status.success() {
        return Err(io::Error::other(
            "could not identify the current Windows user",
        ));
    }
    let identity = String::from_utf8_lossy(&identity.stdout).trim().to_owned();
    let permission = if directory {
        format!("{identity}:(OI)(CI)F")
    } else {
        format!("{identity}:F")
    };
    let result = Command::new("icacls")
        .arg(path)
        .arg("/inheritance:r")
        .arg("/grant:r")
        .arg(permission)
        .output()?;
    if !result.status.success() {
        return Err(io::Error::other(format!(
            "icacls failed: {}",
            String::from_utf8_lossy(&result.stderr).trim()
        )));
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::{KeyGenerationError, generate};
    use crate::config::KeyPaths;
    use std::{fs, path::PathBuf, time::SystemTime};

    #[test]
    fn generates_rsa_3072_keys_outside_the_repository_and_does_not_overwrite() {
        use rsa::{
            RsaPrivateKey, RsaPublicKey,
            pkcs8::{DecodePrivateKey, DecodePublicKey},
            traits::PublicKeyParts,
        };

        let root = test_directory();
        let public_path = root.join("realtime-public.pem");
        let private_path = root.join("quarkus").join("realtime-private.pem");
        let paths = KeyPaths {
            public_key: public_path.clone(),
            private_key: Some(private_path.clone()),
        };

        let generated = generate(&paths, false).unwrap();
        assert_eq!(generated.public_key, public_path);
        assert_eq!(generated.private_key, private_path);
        let public_pem = fs::read_to_string(&generated.public_key).unwrap();
        assert!(public_pem.starts_with("-----BEGIN PUBLIC KEY-----"));
        let private_pem = fs::read_to_string(&generated.private_key).unwrap();
        assert!(private_pem.starts_with("-----BEGIN PRIVATE KEY-----"));
        let public_key = RsaPublicKey::from_public_key_pem(&public_pem).unwrap();
        let private_key = RsaPrivateKey::from_pkcs8_pem(&private_pem).unwrap();
        assert_eq!(public_key.n().bits(), 3072);
        assert_eq!(public_key, private_key.to_public_key());

        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            assert_eq!(
                fs::metadata(&generated.private_key)
                    .unwrap()
                    .permissions()
                    .mode()
                    & 0o777,
                0o600
            );
        }

        let existing_public = fs::read(&public_path).unwrap();
        assert!(matches!(
            generate(&paths, false),
            Err(KeyGenerationError::FilesExist { .. })
        ));
        assert_eq!(fs::read(&public_path).unwrap(), existing_public);
        let _ = fs::remove_dir_all(root);
    }

    #[test]
    fn rotation_requires_explicit_opt_in_and_keeps_backups() {
        let root = test_directory();
        let public_path = root.join("realtime-public.pem");
        let private_path = root.join("quarkus").join("realtime-private.pem");
        let paths = KeyPaths {
            public_key: public_path,
            private_key: Some(private_path),
        };
        let first = generate(&paths, false).unwrap();
        let old_public = fs::read(&first.public_key).unwrap();
        let rotated = generate(&paths, true).unwrap();

        assert_eq!(rotated.backups.len(), 2);
        assert!(rotated.backups.iter().all(|backup| backup.exists()));
        assert_ne!(fs::read(&rotated.public_key).unwrap(), old_public);
        let _ = fs::remove_dir_all(root);
    }

    #[test]
    fn refuses_to_rotate_a_mismatched_pair_without_changing_either_file() {
        let root = test_directory();
        let public_path = root.join("realtime-public.pem");
        let private_path = root.join("quarkus").join("realtime-private.pem");
        let paths = KeyPaths {
            public_key: public_path.clone(),
            private_key: Some(private_path.clone()),
        };
        generate(&paths, false).unwrap();
        fs::write(&private_path, b"not the matching private key").unwrap();
        let public_before = fs::read(&public_path).unwrap();
        let private_before = fs::read(&private_path).unwrap();

        assert!(matches!(
            generate(&paths, true),
            Err(KeyGenerationError::RotationRequiresMatchingPair)
        ));
        assert_eq!(fs::read(&public_path).unwrap(), public_before);
        assert_eq!(fs::read(&private_path).unwrap(), private_before);
        let _ = fs::remove_dir_all(root);
    }

    #[test]
    fn refuses_private_key_paths_inside_the_realtime_project() {
        let project_directory = PathBuf::from(env!("CARGO_MANIFEST_DIR"));
        let paths = KeyPaths {
            public_key: project_directory.join("keys").join("test-public.pem"),
            private_key: Some(project_directory.join("keys").join("test-private.pem")),
        };
        assert!(matches!(
            generate(&paths, false),
            Err(KeyGenerationError::PrivateKeyInsideRepository(_))
        ));
    }

    fn test_directory() -> PathBuf {
        std::env::temp_dir().join(format!(
            "jchat-realtime-key-test-{}-{}",
            std::process::id(),
            SystemTime::now()
                .duration_since(SystemTime::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ))
    }
}
