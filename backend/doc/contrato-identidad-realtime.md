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

## Bootstrap de identidad y primer dispositivo

1. Con una sesión de cuenta verificada, pedir
   `POST /api/identities/bootstrap-challenges`. La respuesta contiene
   `challengeId`, `identityId`, `nonce` (32 bytes) y `expiresAt`.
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
   queda `ACTIVE` solo tras validar ambas firmas.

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
`iss=quarkus-java-native` (configurable), `aud=jchat-realtime`, `sub` igual al
UUID de identidad, `device_id`, `groups`, `permissions` (`realtime:connect` y
`realtime:send`), `typ=access`, `iat`, `exp` y `jti`.

Quarkus publica la clave pública en `/.well-known/jwks.json`; la configuración
actual también requiere el PEM público X.509 y el PEM privado PKCS#8 mediante
`REALTIME_JWT_PUBLIC_KEY_PATH` y `REALTIME_JWT_PRIVATE_KEY_PATH`. RSA debe ser
de 2048 bits o más. El privado debe permanecer fuera del repositorio y no debe
montarse en el gateway Rust.

El cliente abre `/ws` con `Authorization: Bearer <accessToken>` y el
subprotocolo `jchat.v1`. En navegadores sin soporte de headers, se permite
`jchat.auth.<accessToken>` como subprotocolo adicional; el proxy debe redactar
ese valor de logs.

Los tokens emitidos antes de revocar un dispositivo pueden seguir siendo
válidos hasta cinco minutos. No existe todavía una lista distribuida de
revocación o cierre remoto de WebSockets.

## Migración

Aplicar manualmente `migracion_identidad_dispositivos.sql` en PostgreSQL antes
de desplegar las entidades nuevas. La migración es aditiva y asume que ya
existen `public."user"` y `auth_sessions`. No crea identidades para cuentas
existentes; cada cuenta debe completar el bootstrap con una clave generada en
su cliente. El gateway solo acepta el JWT dedicado con audiencia
`jchat-realtime`, no los tokens de transición de login.
