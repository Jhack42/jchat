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
- Los eventos `delete_message` se validan contra la identidad del WebSocket y
  un plazo de 60 horas, y se retransmiten solo a dispositivos conectados de las
  dos identidades. El dispositivo receptor devuelve `confirm_message_deletion`
  solo después de aplicar el cambio local; Rust reenvía `message_deletion_confirmation`
  al remitente sin guardar ninguno de esos eventos en RAM ni PostgreSQL. El ACK de
  retransmisión no equivale a la confirmación del dispositivo. Un dispositivo
  desconectado no recibirá el borrado más tarde.
- Aviso temporal `recipient_online` a los emisores que tenían un envío pendiente
  para esa ruta. El aviso contiene únicamente identidad/dispositivo del
  destinatario; no conserva contenido ni se mantiene después de reiniciar Rust.
- Retransmisión en tiempo real de archivos fragmentados entre dispositivos
  conectados. Rust valida el emisor, destinatario, tamaño e integridad de cada
  fragmento, aplica backpressure con buffers binarios acotados y retransmite
  ACKs emitidos por el dispositivo receptor tras guardar cada fragmento. Solo
  mantiene metadatos efímeros para enrutar la transferencia; no persiste ni
  encola archivos o fragmentos, incluso en modo `RAM`.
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

El límite de mensajes `REALTIME_MAX_MESSAGE_BYTES` es 14 MiB
(`14680064` bytes) por defecto, suficiente para un GIF de hasta 10 MiB codificado
en Base64URL y el evento WebSocket que lo contiene. Si defines esta variable en
tu despliegue, usa al menos ese valor y reinicia el gateway. En modo `RAM`, el
límite predeterminado por destinatario de 16 MiB permite mantener un mensaje
GIF grande en cola; para más de uno, aumenta ese límite sin superar el máximo
global configurado.

Los archivos usan frames binarios independientes de ese límite de mensaje:
`REALTIME_MAX_FILE_SIZE_BYTES` permite hasta 3 GiB por archivo por defecto,
`REALTIME_FILE_CHUNK_SIZE_BYTES` fija fragmentos de 256 KiB y
`REALTIME_MAX_ACTIVE_FILE_TRANSFERS` limita los metadatos de transferencias
simultáneas (4096 por defecto). El tamaño de fragmento debe coincidir con el
cliente Android. Cada frame contiene la marca `JCF1`, UUID de transferencia,
índice, longitud, SHA-256 del fragmento y sus bytes. Android mantiene el progreso
verificado localmente y envía como máximo cuatro fragmentos antes de esperar sus
ACKs. Un destinatario desconectado no recibe una cola pendiente ni contenido;
Realtime conserva solo una notificación efímera de presencia para avisar al
emisor cuando regrese. El emisor conserva el archivo y vuelve a negociar al
recibir `recipient_online` o al reconectar. Tras
reiniciar Rust se pierde únicamente el estado de enrutamiento temporal: ambos
dispositivos negocian de nuevo con sus copias locales. La política de mensajes
`NONE` no cambia.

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

Para la comprobación persistente de autorización, Rust usa
`REALTIME_AUTHORIZATION_BASE_URL` (predeterminado `http://127.0.0.1:9016`) y
el mismo `REALTIME_ADMIN_TOKEN`. En el handshake y en el heartbeat consulta
Quarkus por la identidad, el dispositivo y la sesión; si la consulta falla o
declina la autorización, Rust rechaza o cierra la conexión. No se almacena
contenido de mensajes ni un historial de revocaciones.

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
`identity_ref`, `device_name`, `device_signing_public_key`, `platform` y
`session_id`, además de `sub` (identity ID), `device_id` y `jti`. La clave
pública de firma está vinculada al dispositivo ACTIVE por Quarkus; nunca se
incluye una clave privada. `session_id` es la sesión de autenticación de
Quarkus; `jti` es el identificador distinto del JWT realtime. No se guarda ni
devuelve el JWT completo.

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

Los identificadores, firmas y bytes Base64URL de este ejemplo solo ilustran el
formato y no representan una firma ni una imagen verificables.

```json
{"type":"send","message_id":"UUID","conversation_id":"string opcional","recipient_identity_id":"UUID","recipient_device_id":"UUID","encrypted_payload":"base64url","client_created_at":1700000000000,"sender_sequence":1}
{"type":"acknowledgment","message_id":"UUID","sender_identity_id":"UUID","sender_device_id":"UUID"}
{"type":"read","message_id":"UUID","sender_identity_id":"UUID","sender_device_id":"UUID"}
{"type":"recipient_online","recipient_identity_id":"UUID","recipient_device_id":"UUID"}
{"type":"profile_avatar_policy_update","policy":{"owner_identity_ref":"jchat:identity:v1:ed25519-sha256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA","policy_version":1,"previous_policy_hash":"","privacy_mode":"TLS_ONLY","recipient_identity_refs":["jchat:identity:v1:ed25519-sha256:BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB"],"signing_device_id":"11111111-1111-4111-8111-111111111111","signing_key_id":"dk1:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"},"signature":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"}
{"type":"profile_avatar_publish","manifest":{"identity_ref":"jchat:identity:v1:ed25519-sha256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA","avatar_version":1,"update_id":"22222222-2222-4222-8222-222222222222","previous_manifest_hash":"","status":"AVAILABLE","image_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","image_size_bytes":1200,"mime_type":"image/jpeg","updated_at":1700000000000,"signing_device_id":"11111111-1111-4111-8111-111111111111","signing_key_id":"dk1:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"},"signature":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"}
{"type":"profile_avatar_sync_request","request_id":"33333333-3333-4333-8333-333333333333","owner_identity_ref":"jchat:identity:v1:ed25519-sha256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA","known_version":0,"known_manifest_hash":""}
{"type":"profile_avatar_state","request_id":"33333333-3333-4333-8333-333333333333","manifest":{"identity_ref":"jchat:identity:v1:ed25519-sha256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA","avatar_version":1,"update_id":"22222222-2222-4222-8222-222222222222","previous_manifest_hash":"","status":"AVAILABLE","image_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","image_size_bytes":1200,"mime_type":"image/jpeg","updated_at":1700000000000,"signing_device_id":"11111111-1111-4111-8111-111111111111","signing_key_id":"dk1:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"},"signature":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA","image_bytes":"<JPEG optimizado en Base64URL>"}
{"type":"contact_names_sync_request","request_id":"44444444-4444-4444-8444-444444444444"}
{"type":"contact_names_sync_state","request_id":"44444444-4444-4444-8444-444444444444","contacts":[{"contact_identity_id":"55555555-5555-4555-8555-555555555555","local_name":"Mi contacto"}]}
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
Los eventos `profile_avatar_*` requieren `realtime:profile`, firmas Ed25519
válidas y una política de acceso del propietario. `profile_avatar_policy_update`,
`profile_avatar_publish`, `profile_avatar_updated` y `profile_avatar_sync_request`
transportan metadatos solamente. Como respuesta a una solicitud autorizada,
`profile_avatar_state` puede incluir `image_bytes`: el JPEG optimizado
codificado Base64URL, limitado a 512 KiB antes de codificar. Rust verifica el
tamaño declarado, los marcadores JPEG y el SHA-256 firmado antes de retransmitir
al dispositivo solicitante. El tamaño máximo de trama para este evento es
768 KiB; los límites habituales de mensajes permanecen vigentes para los demás
eventos. `contact_names_sync_request` y `contact_names_sync_state` sincronizan
los nombres personales guardados para contactos: el gateway solo los envía a
dispositivos de la misma identidad autenticada, no los envía a los contactos
nombrados ni los persiste. Cada lista admite hasta 1.000 nombres de hasta 120
caracteres.

Para archivos, los eventos de control JSON son `file_transfer_start`,
`file_transfer_resume`, `file_transfer_accept`, `file_chunk_ack`,
`file_transfer_complete`, `file_transfer_cancel` y `file_transfer_error`.
Rust devuelve `file_transfer_status` al emisor y reenvía `file_transfer_offer`
o `file_transfer_resume` al destinatario, conservando `client_created_at` del
emisor para que el historial local ordene el contenido por su fecha de origen.
Si un cliente antiguo no envía la marca, el evento conserva el valor predeterminado
y el receptor usa su fecha local. El receptor anuncia los índices que ya verificó;
el gateway no conserva ese bitmap. Cada `file_chunk_ack` confirma
una escritura local verificada, no solo el relay de Rust. El receptor verifica
el SHA-256 final antes de indicar que la transferencia terminó. La carga útil
del archivo viaja únicamente en frames binarios y Rust no la registra ni guarda.

## Señalización de llamadas — Fase 1 y 2

Rust conserva exclusivamente el estado temporal de señalización en RAM dentro
de la instancia actual del gateway. No añade tablas, migraciones, PostgreSQL,
grabaciones, historial ni persistencia de SDP o candidatos ICE.

Los eventos son independientes de mensajería y archivos. Usan una envoltura
versionada con `protocol_version`, `call_id`, `event_id`, identidades,
dispositivos, `kind` (`VOICE` o `VIDEO`), fechas de creación y expiración.
Los eventos de cliente admitidos son `call_invite`, `call_ringing`,
`call_accept`, `call_reject`, `call_busy`, `call_offer`, `call_answer`,
`ice_candidate`, `call_end`, `call_cancel`, `call_timeout` y
`call_heartbeat` y `call_connected`. El gateway también puede enviar
`call_invitation_cancelled` a los dispositivos invitados que no ganaron la
aceptación multidispositivo, y `call_timeout` al vencer una invitación, el
lease activo o la ventana de recuperación.

Rust valida el JWT, la identidad y el dispositivo del remitente. También
verifica participantes, tipo de llamada, protocolo, expiración, duplicados y
transiciones permitidas. Los códigos de error incluyen
`call_not_found`, `call_already_accepted`, `call_invalid_state`,
`call_invalid_participant`, `call_duplicate_event`, `call_recipient_offline`,
`call_permission_denied`, `call_protocol_invalid`,
`call_capacity_exceeded` y `call_rate_limited`.

La máquina de estados RAM contiene `RINGING`, `CONNECTING`, `CONNECTED`,
`RECONNECTING`, `ENDED`, `REJECTED`, `CANCELLED`, `TIMEOUT`, `BUSY` y
`FAILED`. El primer dispositivo que acepta adquiere la llamada dentro del
registro protegido por mutex. Las aceptaciones posteriores se rechazan.
Los demás dispositivos invitados reciben `call_invitation_cancelled`.
Cada dispositivo tiene una sola respuesta definitiva; responder otra vez o
aceptar tras rechazar no cambia el resultado. Rust envía `call_reject` o
`call_busy` al emisor original cuando todos los dispositivos han respondido.

La expiración de la invitación y el lease de la llamada aceptada son
independientes. Los valores iniciales son 30 segundos para la invitación, 120
segundos para el lease activo, 30 segundos de tolerancia a desconexión WebSocket
y un segundo entre limpiezas. Se configuran con
`REALTIME_CALL_INVITATION_TTL_SECONDS`,
`REALTIME_CALL_ACTIVE_LEASE_SECONDS`,
`REALTIME_CALL_RECOVERY_GRACE_SECONDS` y
`REALTIME_CALL_CLEANUP_INTERVAL_SECONDS`. El lease debe ser mayor que el
timeout de heartbeat WebSocket configurado.

Los pong de WebSocket de mensajería no renuevan un lease de llamada. Una llamada
activa debe enviar `call_heartbeat` desde su ciclo de vida; Rust valida que la
identidad y dispositivo autenticados sean participantes y que el dispositivo
receptor sea el que ganó la aceptación. Se limita cada participante a un
heartbeat cada 10 segundos. Reenviar oferta, respuesta o candidato ICE también
renueva el lease. `call_connected` valida y cambia el estado de señalización a
`CONNECTED`, pero es un reporte del participante: Rust no puede inspeccionar ni
certificar el estado multimedia real del PeerConnection.

Una desconexión temporal conserva el estado durante la ventana de recuperación;
reconectar dentro de ella restaura la llamada. Una reconexión posterior no la
revive. Rust controla los timeouts y notifica únicamente a dispositivos
conectados; bajo `NONE` no conserva invitaciones pendientes. Las llamadas se
eliminan al terminar, vencer sus límites o reiniciarse el proceso.

El registro admite como máximo 4.096 llamadas y 524.288 `event_id` deduplicados
durante una ventana de 10 minutos. Al alcanzar un límite, Rust rechaza nuevos
eventos con `call_capacity_exceeded` en vez de permitir crecimiento ilimitado.
La coordinación es atómica dentro de una instancia Rust; varias réplicas no
compartirán llamadas sin sticky routing o coordinación distribuida.

Android conserva permisos y bloqueos en `call_access_rules` dentro de su base
local SQLCipher, con ámbito de servidor, cuenta e identidad. Una regla ausente
deniega la llamada; bloquear elimina el permiso previo y desbloquear no lo
restaura. Al recibir `call_invite`, la app comprueba la identidad remitente del
envelope generado por Rust a partir del principal autenticado y envía un rechazo
genérico si la regla local no autoriza la llamada. No se envían permisos ni
bloqueos a Quarkus, Rust o PostgreSQL, y Rust no puede verificar las reglas
locales.

Estas reglas son específicas de cada instalación Android; no se sincronizan
entre dispositivos. Una app receptora modificada puede omitir la comprobación,
por lo que este control no constituye autorización impuesta por el servidor.
Si el destinatario no tiene dispositivos conectados, Rust responde
`call_recipient_offline`, salvo invitaciones `VOICE` con un dispositivo activo
registrado para FCM. En ese caso Rust conserva únicamente el estado de llamada
en su registro RAM acotado y con TTL normal; consulta los dispositivos push
activos en Quarkus y envía a FCM solo `kind=call_invite`, `call_id`,
identidades/dispositivos de caller y recipient, `call_type`, `created_at` y
`expires_at`. El TTL FCM no supera el tiempo restante de la invitación. El push
es solo una pista para despertar/notificar: al reconectar, el dispositivo
autenticado recibe de Rust el `call_invite` pendiente reenviado con la identidad
del caller validada por el principal original. Rust conserva solo los metadatos
de invitación necesarios para ese reenvío; ni invitaciones ni señalización se
persisten, y SDP/ICE, medios o contenido de mensajes no se envían en push. Android
debe ignorar pushes expirados y deduplicar por `call_id`. Solo el primer
dispositivo autorizado que acepte en Rust gana la llamada. Este fallback es solo
para voz; vídeo conserva el comportamiento WebSocket existente.

Android ya tiene señalización y una capa WebRTC para audio con heartbeat,
detección de cambios de red y reinicio ICE. También procesa el FCM de voz,
publica notificaciones CallStyle y activa un servicio foreground integrado con
Core-Telecom desde que recibe una invitación autorizada, para conservar el timbrado
al bloquear la pantalla. Las señales recibidas en segundo plano no se descartan.
Android puede aplazar o suprimir conexiones
y notificaciones, especialmente después de «Forzar detención», y la validación
entre dispositivos físicos sigue pendiente. Sin TURN la conexión P2P no
funciona en todas las combinaciones de NAT/firewall. Videollamadas y
credenciales TURN siguen pendientes. Los eventos de llamada perdida/recibida/
rechazada deberán pasar por el pipeline de mensajes y respetar la política
activa (`NONE` actualmente), sin convertir el estado WebRTC en historial.

La configuración Android actual consulta `stun.l.google.com:19302/UDP`.
Después, ICE intenta transportar el audio directamente entre los dispositivos
por UDP; esos flujos no atraviesan NGINX ni Rust. No hay un puerto multimedia de
JChat que abrir ni un TURN TCP/TLS de respaldo configurado. La conectividad
depende de que las redes permitan STUN saliente y el tráfico P2P negociado.

## Metadatos de fotos de perfil — Fase 1

Esta fase solo sincroniza manifiestos JSON firmados: identidad propietaria,
versión, hash SHA-256, tamaño, MIME, estado y datos de firma. No se envían bytes
de imagen, no se escriben fotos en Rust y no se modifica PostgreSQL. El archivo
optimizado de `files/profile/` en Android es la fuente del hash; nunca se lee ni
se transmite el original de la galería. El transporte de estos metadatos usa
TLS; E2EE permanece deshabilitado y no se anuncia como disponible.

### Cadena de confianza

- `identity_ref` es la huella de la clave pública Ed25519 de identidad. Cada
  clave de firma de dispositivo se registra en `IdentityDevice`, ligada a la
  identidad local y con estado `ACTIVE` o `REVOKED`.
- El primer dispositivo se activa al validar las pruebas de posesión de las
  claves de identidad y dispositivo. Un dispositivo posterior solo se activa
  tras probar posesión de su clave y recibir la aprobación firmada por otro
  dispositivo activo de esa identidad.
- Quarkus emite un JWT Realtime de vida corta que vincula `identity_ref`,
  `identity_id`, `device_id` y la clave pública de firma registrada. Rust valida
  el JWT RS256 y exige que cada manifiesto esté firmado por esa clave y declare
  la misma identidad y dispositivo. Android obtiene las claves públicas
  activas desde el directorio autenticado de Quarkus y vuelve a comprobar la
  firma antes de guardar un estado recibido. Una clave incluida solamente en
  un evento no es una fuente de confianza.
- La relación identidad-dispositivo y el estado de revocación los determina
  Quarkus; la asociación no se deduce del correo, del nombre ni de un UUID de
  otro servidor. Los JWT ya emitidos pueden seguir válidos hasta cinco minutos,
  según el contrato de identidad existente.

### Autorización de destinatarios

- El propietario controla una lista explícita de concesiones por `identity_ref`
  y activa/desactiva el uso de esa lista desde la privacidad del perfil. Las
  concesiones se firman con una clave de dispositivo autorizada y se replican
  entre dispositivos del propietario. Cada concesión autoriza a la identidad
  completa: Rust entrega los metadatos a todos sus dispositivos activos. El
  propio propietario también puede sincronizar su foto entre dispositivos.
- Guardar un contacto, iniciar una conversación, encontrar una cuenta por
  correo o conocer su `identity_ref` no concede por sí solo permiso. La lista
  guardada solo determina a quién aplica la opción explícita de compartir.
- Rust mantiene políticas y estados de avatar únicamente en memoria y los
  descarta al reiniciar. Sin una política válida o ante una política obsoleta,
  una versión regresiva o un conflicto, falla cerrado y no distribuye el
  manifiesto. Las actualizaciones contiguas deben encadenar el hash anterior;
  dos contenidos distintos con la misma versión se reportan como conflicto.
  Si el receptor se perdió versiones mientras estaba desconectado, acepta el
  estado posterior firmado como checkpoint y no puede verificar los eslabones
  que no recibió.
- Al reconectar, el propietario vuelve a anunciar su política y su manifiesto;
  los dispositivos receptores comparan versión/hash y solicitan la imagen
  únicamente si no tienen una copia local válida. La respuesta se envía por
  WebSocket con TLS_ONLY; Android verifica firma, tamaño, SHA-256 y decodificación
  JPEG, y guarda la copia bajo `files/profile/`. Rust solo retransmite los bytes
  transitoriamente en memoria: no los registra ni persiste. Si el propietario no
  está conectado, no hay descarga ni almacenamiento diferido en el servidor; se
  reintenta en una conexión posterior. Una revocación notifica también a las
  identidades previamente autorizadas para que eliminen su copia.

TLS protege el transporte, pero no hay confidencialidad frente al gateway ni
cifrado E2EE para las fotos. No se almacenan imágenes en Rust o Quarkus, no se
modifica PostgreSQL y no se sincronizan fotos entre servidores.
