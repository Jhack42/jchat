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
`platform`, `session_id` de la sesión de autenticación, `groups`, `permissions`
(`realtime:connect` y `realtime:send`), `typ=access`, `iat`, `exp` y `jti`
propio del JWT realtime. El `iss` genérico `quarkus-java-native` no debe
reutilizarse en despliegues federados. Rust obtiene estos valores únicamente
del token RS256 validado; no acepta esos identificadores del cliente WebSocket.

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
resuelva la identidad local y el dispositivo activo del destinatario antes de
enviar. El endpoint exige una sesión móvil verificada y no devuelve claves
privadas. El gateway recibe únicamente `identityId`, `deviceId`, `messageId` y
el payload opaco.

Los tokens emitidos antes de revocar un dispositivo pueden seguir siendo
válidos hasta cinco minutos. No existe todavía una lista distribuida de
revocación o cierre remoto de WebSockets.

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
