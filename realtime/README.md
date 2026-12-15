# JChat Realtime

Gateway WebSocket en Rust, Axum y Tokio. Valida tokens Realtime RS256 de
Quarkus, reenvía paquetes opacos y puede conservar temporalmente mensajes
pendientes en RAM. No descifra mensajes ni usa PostgreSQL.

## Alcance actual

- Conexiones y presencia solo en memoria de este proceso.
- Límite configurable por dispositivo, colas acotadas, ping/pong y timeout.
- Deduplicación y rutas de ACK temporales, locales al proceso.
- `GET /health/live`, `GET /health/ready`, `GET /ws` y un inventario
  administrativo de conexiones protegido por bearer interno.
- Reenvío de paquetes `send`, ACK de entrega y evento `read` entre conexiones
  activas del mismo proceso. La entrega se realiza a todos los dispositivos
  activos autorizados de la identidad destinataria; el dispositivo elegido por
  Quarkus ya no determina si el mensaje puede entregarse.
- Aviso temporal `recipient_online` a los emisores que tenían un envío pendiente
  para esa ruta. El aviso contiene únicamente identidad/dispositivo del
  destinatario; no conserva contenido ni se mantiene después de reiniciar Rust.
- No incluye todavía NATS, Redis, persistencia duradera de entregas, federación ni
  revocación distribuida inmediata. Un destinatario desconectado no recibe una
  entrega posterior automáticamente: Rust avisa al emisor conectado cuando el
  destinatario vuelve y el emisor reintenta con el mismo `message_id`.
- `NONE` no conserva mensajes pendientes. `RAM` conserva sobres cifrados
  temporalmente con TTL y límites por destinatario/globales.

## Ejecutar

Requiere Rust estable. No se usa `.env`; los valores predeterminados de bind,
emisor, audiencia, límites y heartbeat están definidos en `src/config.rs`.
Desde esta carpeta, genera el par una vez por entorno:

```powershell
cargo run -- keys generate
```

El programa guarda la clave pública y la privada en el directorio seguro de
claves del usuario. En Windows: `%LOCALAPPDATA%\JChat\Realtime\keys`. En Linux:
`~/.config/jchat/secrets/realtime`. La clave privada se usa únicamente para
firmar tokens en Quarkus; el gateway solo carga la pública. El generador muestra
los comandos de PowerShell para configurar las dos rutas en el entorno de
Quarkus. Configúralas en la terminal que ejecuta Quarkus y reinicia ese servicio.

Luego inicia el gateway:

```powershell
cargo run --release -- run
```

La modalidad se configura con `REALTIME_MESSAGE_PERSISTENCE_MODE`:

- `NONE` (predeterminado): no conserva mensajes pendientes.
- `RAM`: conserva mensajes hasta el TTL o la confirmación de entrega.
- `POSTGRESQL`: se rechaza explícitamente; todavía no está implementado.

En modo RAM, también puedes configurar:

- `REALTIME_RAM_MESSAGE_TTL_SECONDS` (86400).
- `REALTIME_RAM_MAX_MESSAGES_PER_RECIPIENT` (1000).
- `REALTIME_RAM_MAX_BYTES_PER_RECIPIENT` (16777216).
- `REALTIME_RAM_MAX_BYTES_GLOBAL` (134217728).
- `REALTIME_RAM_CLEANUP_INTERVAL_SECONDS` (60).

El valor debe coincidir con `REALTIME_MESSAGE_PERSISTENCE_MODE` en Quarkus.

Cuando RAM acepta un mensaje pendiente, Rust puede avisar a Quarkus mediante
`REALTIME_NOTIFICATION_BASE_URL` (predeterminado `http://127.0.0.1:9016`) usando
el mismo `REALTIME_ADMIN_TOKEN`. El evento interno contiene únicamente
`identityId`, `deviceId` y `messageId`; no incluye payload, texto ni claves.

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

## Inventario administrativo de conexiones

Quarkus consulta únicamente las rutas fijas `GET /admin/v1/status`,
`GET /admin/v1/connections` y `GET /admin/v1/connections/{connectionId}`.
Rust mantiene la lista en memoria y devuelve solo conexiones vivas de ese
proceso. El ID de instancia se genera al arrancar; no existe agregación entre
varios gateways.

Configura el mismo secreto aleatorio de al menos 32 bytes en Quarkus y Rust
como `REALTIME_ADMIN_TOKEN`. Si no está configurado, las rutas internas quedan
deshabilitadas. Para un gateway en otra máquina, define
`REALTIME_ADMIN_BASE_URL` en Quarkus con una URL HTTPS; HTTP solo se permite
para `localhost`/loopback. Restringe además el puerto Rust a la red privada de
Quarkus. El secreto autentica esta llamada interna y no es una credencial de
usuario.

En Windows PowerShell, genera un secreto para copiarlo de forma segura a las
variables de entorno protegidas de ambos servicios:

```powershell
$bytes = New-Object byte[] 32
$rng = [Security.Cryptography.RandomNumberGenerator]::Create()
$rng.GetBytes($bytes)
$adminToken = ([BitConverter]::ToString($bytes)).Replace("-", "").ToLowerInvariant()
$rng.Dispose()
$env:REALTIME_ADMIN_TOKEN = $adminToken
```

Usa el mismo valor en el entorno de los procesos Quarkus y Rust (por ejemplo,
copiándolo a sus respectivas sesiones de PowerShell). Inicia Quarkus desde
`backend` con `.\gradlew.bat quarkusDev`, Rust desde `realtime` con
`cargo run --release -- run`, y Next.js desde `web` con `pnpm dev` y
`NGINX_API_URL=http://127.0.0.1:8080`. La web consulta Quarkus mediante
`/bak/api/...` en NGINX. Entra al panel como administrador. La página web sondea
Quarkus cada cinco segundos; el navegador nunca se conecta directamente a
Rust. Los timestamps son milisegundos Unix. `lastActivityAt` se actualiza al
recibir frames WebSocket. La IP no se recopila: Rust no confía en headers de
proxy enviados libremente y actualmente no registra una IP de origen confiable.

En Windows, para evitar que Quarkus y Rust arranquen con secretos distintos,
puedes iniciar ambos desde la raíz del repositorio con:

```powershell
.\realtime\scripts\start-local-stack.ps1
```

El script genera un secreto aleatorio solo en memoria y lo heredan los dos
procesos; no lo imprime ni lo guarda. Abre una ventana para cada servicio y
fija la URL local de Rust en Quarkus. También pasa las rutas de la clave pública
y privada al mismo par RSA que usan ambos servicios. Requiere que los puertos
9016 y 9020 estén libres, que el par RSA ya exista y que las variables necesarias
para Quarkus (por ejemplo, las de PostgreSQL) estén configuradas en la sesión
que ejecuta el script. No inicia NGINX, Next.js ni PostgreSQL. Cierra las
instancias previas antes de usarlo. Para despliegues o servicios iniciados por
separado, configura el mismo par RSA y secreto en el entorno de ambos servicios
y reinícialos.

También puedes generar el par inicial desde **Perfil del servidor** en la web.
Quarkus escribe ambas claves en el directorio seguro descrito arriba. La
generación solo se permite una vez; después debes reiniciar Quarkus y Rust para
cargar el nuevo par.

Los JWT nuevos incluyen claims firmados de `user_id`, `username`,
`identity_ref`, `device_name`, `platform` y `session_id`, además de `sub`
(identity ID), `device_id` y `jti`. `session_id` es la sesión de autenticación
de Quarkus; `jti` es el identificador distinto del JWT realtime. No se guarda
ni devuelve el JWT completo. Tokens emitidos antes de este cambio pueden no
tener esos claims hasta su renovación o reconexión.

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
{"type":"send","message_id":"UUID","conversation_id":"string opcional","recipient_identity_id":"UUID","recipient_device_id":"UUID","encrypted_payload":"base64url","client_created_at":1700000000000,"sender_sequence":1}
{"type":"acknowledgment","message_id":"UUID","sender_identity_id":"UUID","sender_device_id":"UUID"}
{"type":"read","message_id":"UUID","sender_identity_id":"UUID","sender_device_id":"UUID"}
{"type":"recipient_online","recipient_identity_id":"UUID","recipient_device_id":"UUID"}
```

`encrypted_payload` es opaco para el servidor. Un evento `send` requiere el
permiso `realtime:send`; el token también debe incluir `realtime:connect`.
Los campos nuevos son opcionales para compatibilidad con clientes anteriores.
`client_created_at` y `sender_sequence` se conservan durante reintentos.
La respuesta `acknowledgment` puede indicar `accepted_forwarded`,
`accepted_queued`, `duplicate_accepted`, `recipient_offline`,
`rejected_invalid`, `rejected_unauthorized`, `rejected_expired` o
`rejected_capacity`.
Entregas y ACKs se aceptan solo mientras la ruta del mensaje exista en memoria.
El evento `read` se acepta únicamente para una entrega pendiente y reenvía
`ServerEvent::Read` al remitente. El gateway no descifra ni persiste el payload.
