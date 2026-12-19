use jchat_realtime::{
    auth::TokenValidator,
    config::{KeyPaths, Settings, SettingsError},
    keys, server,
};
use std::{
    error::Error,
    io::{self, Write},
    net::SocketAddr,
    path::{Path, PathBuf},
};
use tracing_subscriber::EnvFilter;

#[tokio::main]
async fn main() -> Result<(), Box<dyn Error>> {
    tracing_subscriber::fmt()
        .with_env_filter(
            EnvFilter::try_from_default_env().unwrap_or_else(|_| EnvFilter::new("info")),
        )
        .init();

    match command()? {
        Command::Run => run_server().await,
        Command::GenerateKeys { rotate } => {
            generate_keys(&KeyPaths::from_env(), rotate)?;
            Ok(())
        }
        Command::RecoverPublicKey => {
            let paths = KeyPaths::from_env();
            let public_key = jchat_realtime::keys::recover_public_key(&paths)?;
            println!("Clave pública Realtime disponible en {}", public_key.display());
            Ok(())
        }
        Command::Help => {
            print_usage();
            Ok(())
        }
    }
}

enum Command {
    Run,
    GenerateKeys { rotate: bool },
    RecoverPublicKey,
    Help,
}

fn command() -> Result<Command, io::Error> {
    let args = std::env::args().skip(1).collect::<Vec<_>>();
    let args = args.iter().map(String::as_str).collect::<Vec<_>>();
    match args.as_slice() {
        [] | ["run"] => Ok(Command::Run),
        ["keys", "generate"] => Ok(Command::GenerateKeys { rotate: false }),
        ["keys", "generate", "--rotate"] => Ok(Command::GenerateKeys { rotate: true }),
        ["keys", "recover-public"] => Ok(Command::RecoverPublicKey),
        ["--help"] | ["-h"] => Ok(Command::Help),
        _ => Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            "comando no válido; usa --help para ver los comandos",
        )),
    }
}

async fn run_server() -> Result<(), Box<dyn Error>> {
    let settings = load_settings_with_key_prompt()?;
    let address: SocketAddr = settings.bind_address.parse()?;
    let listener = tokio::net::TcpListener::bind(address).await?;
    tracing::info!(%address, "JChat Realtime listening");
    server::serve(listener, settings).await?;
    Ok(())
}

fn load_settings_with_key_prompt() -> Result<Settings, Box<dyn Error>> {
    loop {
        match Settings::from_env() {
            Ok(settings) => {
                match TokenValidator::new(
                    &settings.jwt_public_key,
                    settings.jwt_issuer.clone(),
                    settings.jwt_audience.clone(),
                    settings.jwt_key_id.clone(),
                ) {
                    Ok(_) => return Ok(settings),
                    Err(error) => {
                        println!(
                            "La clave pública no es compatible con el validador JWT RS256: \
                             {error}"
                        );
                    }
                }
            }
            Err(error @ SettingsError::KeyFile { .. })
            | Err(error @ SettingsError::InvalidPublicKey { .. }) => {
                println!("No se pudo validar la clave pública: {error}");
            }
            Err(error) => return Err(Box::new(error)),
        }

        println!();
        println!("Configuración de la clave pública de Realtime:");
        println!("1. Generar un nuevo par RSA-3072.");
        println!("2. Ya coloqué la clave pública PEM en la ruta indicada; intentar nuevamente.");
        print!("Selecciona 1 o 2: ");
        io::stdout().flush()?;

        let mut choice = String::new();
        if io::stdin().read_line(&mut choice)? == 0 {
            return Err(io::Error::new(
                io::ErrorKind::UnexpectedEof,
                "se cerró la entrada mientras se esperaba la configuración de la clave",
            )
            .into());
        }

        match choice.trim() {
            "1" => match generate_keys(&KeyPaths::from_env(), false) {
                Ok(()) => println!("Par generado; comprobando la clave pública para iniciar."),
                Err(error) => {
                    println!("No se generaron claves: {error}");
                    println!(
                        "Si ya existe un par configurado en Quarkus, define sus rutas antes \
                         de generar o usa la operación explícita de rotación."
                    );
                    println!("Rotación explícita: cargo run -- keys generate --rotate");
                }
            },
            "2" => {
                println!(
                    "Coloca la clave pública RSA PEM en {} y presiona Enter para reintentar.",
                    display_path(&KeyPaths::from_env().public_key)?.display()
                );
                let mut retry = String::new();
                if io::stdin().read_line(&mut retry)? == 0 {
                    return Err(io::Error::new(
                        io::ErrorKind::UnexpectedEof,
                        "se cerró la entrada antes de reintentar",
                    )
                    .into());
                }
            }
            _ => println!("Opción no válida; selecciona 1 o 2."),
        }
    }
}

fn generate_keys(paths: &KeyPaths, rotate: bool) -> Result<(), Box<dyn Error>> {
    if rotate {
        if std::env::var_os("REALTIME_JWT_PUBLIC_KEY_PATH")
            .filter(|value| !value.is_empty())
            .is_none()
            || std::env::var_os("REALTIME_JWT_PRIVATE_KEY_PATH")
                .filter(|value| !value.is_empty())
                .is_none()
        {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "para rotar, define ambas rutas actuales de Quarkus: \
                 REALTIME_JWT_PUBLIC_KEY_PATH y REALTIME_JWT_PRIVATE_KEY_PATH",
            )
            .into());
        }
        let private_path = paths.private_key.as_ref().ok_or_else(|| {
            io::Error::new(
                io::ErrorKind::InvalidInput,
                "REALTIME_JWT_PRIVATE_KEY_PATH no contiene una ruta válida",
            )
        })?;
        println!(
            "Clave pública configurada: {}",
            display_path(&paths.public_key)?.display()
        );
        println!(
            "Clave privada configurada para Quarkus: {}",
            display_path(private_path)?.display()
        );
        println!(
            "La rotación cambia el par RSA usado por Quarkus y puede invalidar tokens \
             emitidos con la clave anterior."
        );
        print!("Escribe ROTATE para continuar: ");
        io::stdout().flush()?;
        let mut confirmation = String::new();
        if io::stdin().read_line(&mut confirmation)? == 0 || confirmation.trim() != "ROTATE" {
            return Err(io::Error::new(io::ErrorKind::Interrupted, "rotación cancelada").into());
        }
    }

    let generated = keys::generate(paths, rotate)?;
    println!("Par RSA-3072 generado sin mostrar su contenido.");
    println!("Clave pública: {}", generated.public_key.display());
    println!(
        "Clave privada (solo Quarkus): {}",
        generated.private_key.display()
    );
    for backup in generated.backups {
        println!("Copia de respaldo de clave anterior: {}", backup.display());
    }
    let public = powershell_literal(&generated.public_key);
    let private = powershell_literal(&generated.private_key);
    println!("Configura Quarkus antes de iniciarlo con:");
    println!("$env:REALTIME_JWT_PRIVATE_KEY_PATH = {private}");
    println!("$env:REALTIME_JWT_PUBLIC_KEY_PATH = {public}");
    Ok(())
}

fn display_path(path: &Path) -> Result<PathBuf, io::Error> {
    if path.is_absolute() {
        Ok(path.to_path_buf())
    } else {
        std::env::current_dir().map(|directory| directory.join(path))
    }
}

fn powershell_literal(path: &Path) -> String {
    let value = path.to_string_lossy().replace('\'', "''");
    format!("'{value}'")
}

fn print_usage() {
    println!("JChat Realtime");
    println!("  cargo run -- run");
    println!("  cargo run -- keys generate");
    println!("  cargo run -- keys generate --rotate");
    println!("  cargo run -- keys recover-public");
}
