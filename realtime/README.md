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

Requiere Rust estable. Usa `.env.example` como referencia: el programa lee las
variables del entorno del proceso y no carga `.env` automáticamente. Configura
la clave **pública** RSA de Quarkus antes de ejecutar:

```powershell
$env:REALTIME_JWT_PUBLIC_KEY_PATH = "C:\keys\realtime-public.pem"
cargo run --release
```

Consulta `.env.example` para límites y valores predeterminados. La clave RSA
privada solo debe existir en Quarkus o en un gestor de secretos. No la montes en
este contenedor.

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
PEM público como solo lectura y define `REALTIME_JWT_PUBLIC_KEY_PATH` al
ejecutar el contenedor. El `Dockerfile` no incluye claves.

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
