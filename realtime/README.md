# JChat Realtime

Gateway WebSocket en Rust, Axum y Tokio. Este primer corte valida tokens de
Realtime RS256 de Quarkus y reenvía paquetes cifrados solo a conexiones activas.
No descifra ni persiste mensajes.

## Alcance actual

- Conexiones y presencia solo en memoria de este proceso.
- Límite configurable por dispositivo, colas acotadas, ping/pong y timeout.
- Deduplicación y rutas de ACK temporales, locales al proceso.
- `GET /health/live`, `GET /health/ready` y `GET /ws`.
- No incluye todavía NATS, Redis, persistencia de entregas, federación ni
  revocación distribuida inmediata. Un destinatario desconectado no recibe una
  entrega posterior; el emisor puede reintentar con el mismo `message_id`.

## Ejecutar

Requiere Rust estable. No se usa `.env`; los valores predeterminados de bind,
emisor, audiencia, límites y heartbeat están definidos en `src/config.rs`.
Desde esta carpeta, genera el par una vez por entorno:

```powershell
cargo run -- keys generate
```

El programa guarda la clave pública en `keys/realtime-public.pem` (ignorada por
Git) y la privada fuera del proyecto, en
`%LOCALAPPDATA%\JChat\Realtime\keys\realtime-private.pem`. La clave privada se
usa únicamente para firmar tokens en Quarkus; el gateway solo carga la pública.
El generador muestra los comandos de PowerShell para configurar las dos rutas
en el entorno de Quarkus. Configúralas en la terminal que ejecuta Quarkus y
reinicia ese servicio.

Luego inicia el gateway:

```powershell
cargo run --release -- run
```

Si falta la clave pública o no es un PEM RSA válido, el inicio ofrece un menú
para generarla o reintentar después de colocar el PEM. No se sobrescriben
archivos existentes. Para rotar un par existente, configura explícitamente
ambas rutas actuales de Quarkus, ejecuta `cargo run -- keys generate --rotate`
y confirma escribiendo `ROTATE`. Solo se rotará un par RSA válido y coincidente;
los archivos anteriores se conservan como respaldos. La rotación puede
invalidar tokens vigentes y requiere reiniciar Quarkus.

Puedes usar `REALTIME_JWT_PUBLIC_KEY_PATH` para cambiar la ruta pública. Para
la generación y rotación también puedes establecer
`REALTIME_JWT_PRIVATE_KEY_PATH`; el archivo privado debe permanecer fuera del
repositorio y no se incluye en Docker.

Para compilar y probar:

```powershell
cargo fmt --check
cargo test
```

## Despliegue

Termina TLS en un proxy HTTPS/WSS de confianza y reenvía `/ws` al puerto 9020.
Limita el acceso directo al puerto del contenedor. Si el proxy registra
`Sec-WebSocket-Protocol`, redacta el token `jchat.auth.*`; para clientes que
admiten headers, usa `Authorization: Bearer ...`.

Construye desde esta carpeta con `docker build -t jchat-realtime .`. Monta el
PEM público como solo lectura en `/app/keys/realtime-public.pem` o define
`REALTIME_JWT_PUBLIC_KEY_PATH` al ejecutar el contenedor. El `Dockerfile` no
incluye claves.

## Contrato de integración

Las rutas de alta de identidad, aprobación de dispositivos y emisión del JWT,
así como el formato exacto de las firmas, están en
[`../backend/doc/contrato-identidad-realtime.md`](../backend/doc/contrato-identidad-realtime.md).

El WebSocket acepta el subprotocolo `jchat.v1`. Eventos de cliente:

```json
{"type":"send","message_id":"UUID","recipient_identity_id":"UUID","recipient_device_id":"UUID","encrypted_payload":"base64url"}
{"type":"acknowledgment","message_id":"UUID","sender_identity_id":"UUID","sender_device_id":"UUID"}
```

`encrypted_payload` es opaco para el servidor. Un evento `send` requiere el
permiso `realtime:send`; el token también debe incluir `realtime:connect`.
Entregas y ACKs se aceptan solo mientras la ruta del mensaje exista en memoria.
