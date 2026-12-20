# Contrato de identidad y Realtime

Quarkus es la autoridad para cuentas, identidades y dispositivos. El cliente
genera y conserva las claves privadas; el backend conserva las claves públicas.
El gateway Rust solo acepta el JWT de Realtime firmado por Quarkus con RS256.

## Formatos criptográficos

- Identidad y dispositivos usan firmas Ed25519.
- Claves públicas Ed25519 raw de 32 bytes y firmas raw de 64 bytes.
- Claves, nonces y firmas se codifican Base64URL sin `=`.
- Los mensajes firmados son texto UTF-8 con campos separados por LF (`\n`), sin
  LF final. No normalizar Unicode ni alterar los valores codificados.
- La clave privada de identidad y las claves privadas de dispositivos nunca se
  envían al servidor.
- `identidad_id` y `dispositivo_id` son identificadores locales de cada
  servidor. La referencia global es
  `jchat:identity:v1:ed25519-sha256:<Base64URL sin padding de SHA-256(clave pública raw)>`.
  Cada instancia calcula la huella; no confía en un valor enviado por el cliente.

## Bootstrap de identidad y primer dispositivo

1. Con una sesión de cuenta verificada, pedir
   `POST /api/identities/bootstrap-challenges`. La respuesta contiene
   `challengeId`, `identityId` (UUID local reservado), `nonce` (32 bytes) y
   `expiresAt`. El UUID no es la referencia global.
2. El cliente genera localmente la clave Ed25519 de identidad y la clave de
   firma del dispositivo; ambas claves públicas son Base64URL sin padding.
3. Las dos claves privadas firman exactamente estas líneas:

   ```text
   JCHAT_IDENTITY_BOOTSTRAP_V1
   <user.id numérico de la cuenta>
   <identityId UUID devuelto>
   <challengeId UUID devuelto>
   <nonce devuelto, como texto Base64URL>
   <identityPublicKey, como texto Base64URL>
   <deviceSigningPublicKey, como texto Base64URL>
   <deviceEncryptionPublicKey o cadena vacía>
   ```

4. Enviar `POST /api/identities/bootstrap` con `challengeId`, `nonce`,
   `identityPublicKey`, `identityProof`, `deviceSigningPublicKey`,
   `deviceProof` y opcionalmente `deviceEncryptionPublicKey`, además de los
   metadatos de nombre/tipo. El desafío es de un solo uso. El primer dispositivo
   queda `ACTIVE` solo tras validar ambas firmas. La respuesta incluye el
   `identityRef` calculado en el servidor junto con los IDs locales.

Para registrar la misma identidad en otra instancia, el cliente repite el
desafío y el alta contra esa instancia con la misma clave pública/privada de
identidad. El segundo servidor crea su propio UUID y vínculo de cuenta. El
usuario debe autenticarse localmente en cada servidor y demostrar posesión de
la clave privada. El mismo correo o un UUID de otra base no demuestra identidad.

## Alta y aprobación de dispositivos posteriores

1. `POST /api/identities/devices/requests` registra un dispositivo `PENDING` y
   devuelve `requestId`, `nonce` y `expiresAt`.
2. El dispositivo solicitante firma el siguiente mensaje con su clave privada
   de firma y envía la firma a
   `POST /api/identities/devices/requests/{requestId}/proof` como
   `requesterProof`:

   ```text
   JCHAT_DEVICE_REQUEST_V1
   <identityId UUID>
   <requestId UUID>
   <nonce devuelto, como texto Base64URL>
   <deviceSigningPublicKey almacenada, como texto Base64URL>
   <deviceEncryptionPublicKey o cadena vacía>
   <nombre normalizado o cadena vacía>
   <tipo normalizado>
   ```

3. Un dispositivo `ACTIVE` consulta
   `GET /api/identities/devices/requests`. Para aprobar, firma el mismo mensaje
   cambiando el dominio por `JCHAT_DEVICE_APPROVAL_V1`; envía
   `approvingDeviceId` y `approvalSignature` a
   `POST /api/identities/devices/requests/{requestId}/approve`.
4. `GET /api/identities/devices` lista los dispositivos. `DELETE
   /api/identities/devices/{deviceId}` revoca uno; no se permite revocar el
   último dispositivo activo.

Las solicitudes pendientes caducan. La aprobación requiere tanto la prueba de
posesión del dispositivo solicitante como la firma de un dispositivo activo.

## JWT para el gateway

Obtener un token con la sesión autenticada de la cuenta llamando a
`POST /api/identities/devices/{deviceId}/realtime-token`. Solo un dispositivo
`ACTIVE` vinculado a esa identidad puede recibirlo. La respuesta contiene
`accessToken`, `tokenType` y `expiresAt`.

El JWT dura 300 segundos y lleva `alg=RS256`, `kid=realtime-rsa-1` (configurable),
`iss` único por instancia (recomendado: su `canonicalOrigin`), `aud=jchat-realtime`,
`sub` igual al UUID local de identidad, `identity_ref` derivada de la clave
pública de identidad, `device_id` local, `user_id`, `username`, `device_name`,
`device_signing_public_key` Base64URL sin padding, `platform`, `session_id` de
la sesión de autenticación, `groups`, `permissions` (`realtime:connect`,
`realtime:send` y `realtime:profile`), `typ=access`, `iat`, `exp` y `jti`
propio del JWT realtime. La clave pública incluida es la que ya está registrada
para ese `device_id` activo; nunca incluye material privado. El `iss` genérico
`quarkus-java-native` no debe reutilizarse en despliegues federados. Rust obtiene
estos valores únicamente del token RS256 validado; no acepta esos
identificadores del cliente WebSocket.

Quarkus publica la clave pública en `/.well-known/jwks.json`; para emitir estos
tokens se requieren el PEM público X.509 y el PEM privado PKCS#8 mediante
`REALTIME_JWT_PUBLIC_KEY_PATH` y `REALTIME_JWT_PRIVATE_KEY_PATH`. En desarrollo,
si no se configuran ambas rutas, la aplicación puede iniciar pero no emitir
tokens realtime. RSA debe ser de 2048 bits o más. El privado debe permanecer
fuera del repositorio y no debe montarse en el gateway Rust.

El cliente abre `/ws` con `Authorization: Bearer <accessToken>` y el
subprotocolo `jchat.v1`. En navegadores sin soporte de headers, se permite
`jchat.auth.<accessToken>` como subprotocolo adicional; el proxy debe redactar
ese valor de logs.

Quarkus expone `GET /api/identities/realtime-route/{userId}` para que Android
resuelva la identidad local y los dispositivos activos del destinatario antes
de enviar o verificar un manifiesto. El endpoint exige una sesión móvil
verificada y devuelve `activeDevices` con `deviceId`, `deviceName` y
`signingPublicKey`; no devuelve claves privadas. Android confía en esta
asociación porque Quarkus calcula `identityRef` desde la clave de identidad y
solo incluye dispositivos `ACTIVE` vinculados a esa identidad. Un evento
Realtime no es por sí solo una fuente de claves confiable.

Al aceptar un mensaje, Rust lo entrega a la ruta de dispositivo solicitada y
también lo replica a los demás dispositivos autenticados de esa identidad que
estén conectados. Cada copia conserva la identidad y el dispositivo originales
del remitente y lleva el `recipient_device_id` del dispositivo receptor, con
confirmación de entrega independiente. La cola offline existente sigue aplicando
a la ruta de dispositivo solicitada.

Los tokens emitidos antes de revocar un dispositivo pueden seguir siendo
válidos hasta cinco minutos. No existe todavía una lista distribuida de
revocación o cierre remoto de WebSockets.

## Metadatos de fotos de perfil — Fase 1

La Fase 1 sincroniza exclusivamente estado y metadatos; no transfiere archivos,
no almacena fotografías en Quarkus o Rust y no cambia el esquema PostgreSQL.
El único modo de privacidad permitido ahora es `TLS_ONLY`. E2EE aparece como
opción futura deshabilitada. La fuente del hash en Android es el JPEG optimizado
local que ya existe en `files/profile/`; el original de la galería no se usa.

### Autoridad y permisos

La cadena de confianza es:

1. `identity_ref` es la huella global de la clave pública Ed25519 de identidad.
2. `IdentityDevice.identityId` relaciona la clave de firma de cada dispositivo
   con la identidad local. Un dispositivo solo pasa a `ACTIVE` tras el
   bootstrap válido o la aprobación firmada por otro dispositivo `ACTIVE`.
3. Quarkus emite un JWT corto con identidad, dispositivo y clave pública de
   firma registrados. Rust verifica el JWT RS256 y exige que la firma Ed25519
   del manifiesto/política corresponda a esa clave y a ese dispositivo.
4. Android solicita la lista autenticada de dispositivos `ACTIVE` al endpoint
   anterior y verifica de nuevo firmas, identidad, dispositivo y huella de
   clave antes de persistir metadatos recibidos.

Los permisos de compartir son una política firmada por el propietario que
enumera destinatarios por `identity_ref`; no por dispositivo. El propietario
activa compartir y selecciona contactos desde el perfil. Una conversación,
una búsqueda por correo o conocer la identidad no autoriza por sí solo.
Quarkus no es fuente de ACLs; Rust conserva la política solo en memoria y la
usa para entregar a todos los dispositivos conectados cuya identidad esté
autorizada. Tras reiniciar Rust, los dispositivos publican nuevamente sus
políticas. Si falta política, firma válida o versión no conflictiva, Rust
rechaza la distribución.

### Manifiesto canónico

Los números (`avatar_version`, `image_size_bytes` y `updated_at`) son decimales
sin ceros iniciales. Los campos se codifican UTF-8 y se separan por LF, sin LF
final ni normalización Unicode. El mensaje Ed25519 firmado es:

```text
JCHAT_PROFILE_AVATAR_V1
<identity_ref>
<avatar_version>
<update_id UUID>
<previous_manifest_hash o cadena vacía>
<AVAILABLE o REMOVED>
<image_sha256 o cadena vacía>
<image_size_bytes>
<image/jpeg o cadena vacía>
<updated_at en milisegundos Unix>
<signing_device_id UUID>
<signing_key_id dk1:...>
```

`AVAILABLE` requiere JPEG, tamaño de 1 a 524288 bytes y hash SHA-256 lowercase
de 64 caracteres hexadecimales. `REMOVED` requiere hash, tamaño y MIME vacíos
(tamaño cero). La firma se codifica Base64URL sin padding. El hash de estado
encadena versiones a partir de las primeras diez líneas, sin los campos de
firma/dispositivo; así un dispositivo autorizado puede volver a firmar el mismo
estado con su propia clave sin cambiar su versión semántica. `previous_manifest_hash`
debe coincidir con el hash conocido cuando se recibe la versión siguiente
contigua. La misma versión con distinto hash es un conflicto y se rechaza. Si
un receptor estuvo desconectado y se saltó versiones, acepta como checkpoint
una versión posterior firmada por un dispositivo activo; en ese caso no puede
verificar la cadena de versiones que no recibió.

### Política canónica y eventos WebSocket

La política firmada utiliza UTF-8, LF y sin LF final:

```text
JCHAT_PROFILE_AVATAR_POLICY_V1
<owner_identity_ref>
<policy_version>
<previous_policy_hash o cadena vacía>
TLS_ONLY
<signing_device_id UUID>
<signing_key_id dk1:...>
<recipient_identity_ref ordenado, una línea por identidad>
```

El hash semántico de política se calcula sobre las primeras cinco líneas más
las líneas ordenadas de destinatarios; la firma cubre además dispositivo y
clave. La versión contigua requiere que `previous_policy_hash` coincida con el
hash local; las versiones saltadas recibidas tras una desconexión se aceptan
como checkpoint firmado. Un contenido distinto para una versión ya conocida
se rechaza como conflicto. Los eventos de texto `profile_avatar_policy_update`,
`profile_avatar_publish`, `profile_avatar_sync_request` y
`profile_avatar_state` solo aceptan manifiestos, hashes, identificadores,
políticas y firmas, excepto la respuesta `profile_avatar_state`, que puede
incluir `image_bytes` codificado Base64URL. `profile_avatar_updated` sigue
siendo solo de metadatos. Rust notifica una revocación a las identidades que
tenían permiso y a las que lo reciben; Android elimina la copia local si deja
de estar autorizado.

Rust mantiene en RAM las versiones/hash actuales y solicitudes pendientes con
TTL de 60 segundos; no persiste fotos ni manifiestos. Los dispositivos
reconectados vuelven a publicar política y estado. Un receptor autorizado pide
la foto al propietario cuando necesita una copia: Android lee únicamente el
JPEG optimizado oficial en `files/profile/`, lo envía en Base64URL con la
respuesta `profile_avatar_state`, y Rust valida tamaño, firma asociada, formato
JPEG y SHA-256 antes de retransmitirlo al dispositivo solicitante. El límite
del JPEG es 512 KiB y el límite de trama Realtime para esa respuesta es 768 KiB.
El receptor vuelve a verificar tamaño/hash y que el JPEG se pueda decodificar,
lo guarda en su propio almacenamiento privado y conserva solo la ruta local en
SQLCipher. La foto original seleccionada en la galería nunca se transmite.

Esta transferencia usa `wss://`/TLS_ONLY: no hay cifrado E2EE y el gateway
puede leer los bytes mientras los retransmite. Rust solo mantiene esos bytes
transitoriamente en memoria; no los escribe en disco, no los incluye en logs ni
los retiene para destinatarios desconectados. Si el propietario no está
conectado, se reintentará en una conexión posterior. No se modifica PostgreSQL,
no se almacena la foto en Quarkus y no se ofrece federación ni revocación
durable entre servidores.

## Consulta administrativa de conexiones

Quarkus expone `GET /api/admin/realtime/status`,
`GET /api/admin/realtime/connections` y
`GET /api/admin/realtime/connections/{connectionId}`. Cada endpoint autentica
la sesión de JChat y exige `ROLE_ADMIN`; Next.js actúa como proxy de sesión y no
conecta directamente a Rust. Quarkus llama únicamente las rutas internas fijas
de Rust con el secreto compartido `REALTIME_ADMIN_TOKEN`, valida sus respuestas
y no devuelve tokens completos ni claves privadas.

Rust mantiene `connectionId`, los claims anteriores disponibles en el JWT,
`connectedAt`, `lastActivityAt` y `state=CONNECTED` solo mientras el socket siga
registrado. Los tiempos se expresan como milisegundos Unix; la actividad se
actualiza al recibir frames. El inventario y los totales representan únicamente
la instancia Rust consultada. No se recopilan IPs: no hay actualmente una
frontera de proxy confiable para determinar la dirección del cliente. El
frontend actualiza los datos mediante polling cada cinco segundos.

## Migración

Aplicar manualmente `migracion_identidad_dispositivos.sql` en PostgreSQL antes
de desplegar las entidades nuevas. La migración es aditiva y asume que ya
existen `public."user"` y `auth_sessions`. No crea identidades para cuentas
existentes; cada cuenta debe completar el bootstrap con una clave generada en
su cliente. El gateway solo acepta el JWT dedicado con audiencia
`jchat-realtime`, no los tokens de transición de login.

El descubrimiento firmado, la rotación de claves y las alianzas bilaterales se
definen en [`protocolo-identidad-portable-y-descubrimiento.md`](./protocolo-identidad-portable-y-descubrimiento.md).
