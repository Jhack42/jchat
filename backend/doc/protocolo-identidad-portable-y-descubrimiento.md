# Protocolo de identidad portable y descubrimiento federado

Estado: implementación parcial. Quarkus publica descriptores Ed25519, permite
consultar otros servidores JChat y enviar propuestas de alianza firmadas.
También permite al administrador aceptar solicitudes y sincronizar esa firma
con el servidor que la inició. La entrega de revocaciones, el transporte de
mensajes y los cambios de Android siguen pendientes. Este contrato no cambia ni
implementa el WebSocket.

## 1. Identidad global y registros locales

La identidad global se reconoce por una clave pública Ed25519, no por el UUID
de una fila, el correo, el nombre de usuario ni el servidor. El dispositivo
genera la clave privada; nunca se envía al servidor. Quarkus conserva la clave
pública raw de 32 bytes.

```text
fingerprint = SHA-256(clave_publica_raw)
identity_ref = "jchat:identity:v1:ed25519-sha256:" +
               Base64URL_sin_padding(fingerprint)
```

`identity_ref` es estable entre servidores. `huella` guarda los 32 bytes del
SHA-256, no la cadena codificada. Las comparaciones de claves y huellas deben
ser de tiempo constante. El algoritmo y la versión forman parte del prefijo:
un cambio futuro de algoritmo no puede reinterpretarse como la misma
identidad.

`identidad_id` sigue siendo un UUID **local a una base de datos/servidor**.
Dos servidores pueden asignar UUID distintos al mismo `identity_ref`. La
pareja `(clave pública, huella)` identifica la identidad criptográfica dentro
de cada base local. Cada servidor verifica la prueba de posesión, guarda su
propia fila `identidades` y su propio vínculo `user_id` en
`vinculos_cuenta_identidad`. El vínculo de cuenta, correo y credenciales solo
autorizan el uso de esa instancia; no son la identidad global.

Los `dispositivo_id` también son locales. Los JWT y las sesiones son emitidos
por una instancia y no se aceptan como credenciales en otra. La API de sesión
debe incluir `identity_ref` además del `sub` local para que los clientes puedan
correlacionar la identidad sin tratar el UUID como global.

### Alta en otra instancia

El alta existente por `POST /api/identities/bootstrap-challenges` y
`POST /api/identities/bootstrap` puede utilizarse en cada instancia: el cliente
presenta la **misma clave pública de identidad**, firma el nuevo desafío con la
clave privada correspondiente y el servidor asigna un nuevo `identidad_id`
local. El servidor calcula la huella; no acepta una huella declarada por el
cliente como prueba. El alta debe devolver ambos valores:

```json
{
  "identityId": "UUID local de esta instancia",
  "identityRef": "jchat:identity:v1:ed25519-sha256:...",
  "deviceId": "UUID local de esta instancia",
  "status": "ACTIVE"
}
```

La respuesta actual aún no incluye `identityRef`. Se necesita agregarlo y
añadir `GET /api/identities/me` (**nuevo**) para devolver `identityId`,
`identityRef`, clave pública y dispositivos locales de la sesión autenticada.
Si el dispositivo no puede demostrar posesión de la clave privada de
identidad, no puede registrar ni reclamar esa identidad en la instancia. Una
cuenta con el mismo correo no sustituye esa prueba.

Este contrato permite registrar la misma identidad desde un dispositivo que
posee la clave privada de identidad. La autorización de dispositivos que no
poseen esa clave sigue siendo local al servidor en la implementación actual;
la emisión y distribución de certificados de dispositivo firmados por la
identidad raíz es una extensión pendiente y no debe asumirse como federada.

## 2. Documento público de descubrimiento

Cada instancia publica su descriptor en:

```http
GET /.well-known/jchat/server.json
```

No hay un directorio central obligatorio. El primer contacto puede iniciarse
por URL ingresada, QR/invitación o un directorio opcional. El directorio solo
ayuda a encontrar descriptores; no es autoridad de identidad ni de confianza.

Ejemplo del objeto `document`:

```json
{
  "schema": "jchat.server-discovery",
  "version": 1,
  "serverId": "UUID estable de la instancia",
  "canonicalOrigin": "https://chat.example",
  "sequence": 12,
  "publishedAt": "2026-01-01T00:00:00Z",
  "expiresAt": "2026-01-02T00:00:00Z",
  "signingKey": {
    "keyId": "server-ed25519-3",
    "algorithm": "Ed25519",
    "publicKey": "Base64URL(raw 32 bytes)",
    "fingerprint": "jchat:server:v1:ed25519-sha256:..."
  },
  "jwt": {
    "issuer": "https://chat.example",
    "jwks": "https://chat.example/.well-known/jwks.json",
    "audience": "jchat-realtime"
  },
  "endpoints": {
    "api": "https://chat.example",
    "realtime": "wss://chat.example/ws",
    "federation": "https://chat.example/api/federation/v1"
  },
  "capabilities": ["portable-identity-v1", "realtime-ws-v1"],
  "federationPolicy": {
    "enabled": true,
    "inbound": "allowlist",
    "outbound": "allowlist",
    "capabilities": ["identity-resolution-v1"]
  }
}
```

La respuesta completa es un sobre:

```json
{
  "document": { "...": "objeto anterior" },
  "signature": {
    "algorithm": "Ed25519",
    "keyId": "server-ed25519-3",
    "value": "Base64URL(firma de 64 bytes)"
  }
}
```

La firma se calcula sobre
`UTF8("JCHAT_SERVER_DESCRIPTOR_V1\n") || JCS(document)`, donde JCS es JSON
Canonicalization Scheme RFC 8785. Rechazar claves JSON duplicadas, campos
desconocidos críticos, firmas inválidas, secuencias inferiores a la última
observada y documentos expirados. La validez máxima de un descriptor es 24
horas; el consumidor puede exigir una vigencia menor.

`serverId` se genera una vez y se conserva al cambiar de dominio. El descriptor
vincula criptográficamente ese ID, el origen canónico, los endpoints, la clave,
el emisor JWT y las políticas/capacidades. Los endpoints de API/JWKS deben usar
HTTPS y Realtime WSS, y pertenecer al mismo origen canónico en la versión 1.
No se aceptan redirecciones a otro origen durante la verificación.

La clave Ed25519 de firma de descriptores es una identidad de servidor y debe
ser distinta de la clave RSA usada para JWT y del certificado TLS. El documento
declara capacidades; no demuestra que funcionen. Android solo mostrará una
capacidad como verificada tras una comprobación real del endpoint.
El descriptor ilustrativo no autoriza a anunciar capacidades que la instancia
todavía no implementa.

## 3. Primer contacto, fijación y rotación de claves

1. Android valida TLS y el origen canónico, descarga el descriptor y verifica
   firma, fechas, secuencia, `serverId` y huellas derivadas de las claves.
2. En primer contacto, la firma prueba coherencia con la clave publicada, pero
   por sí sola no prueba que el dominio pertenece a la entidad esperada. La app
   muestra la huella completa y pide confirmación explícita, preferiblemente
   comparándola con un QR/invitación o canal independiente.
3. Android guarda localmente `serverId`, huella fijada, clave actual,
   secuencia, fecha de expiración y decisión del usuario. Un cambio de clave o
   de `serverId` nunca se acepta silenciosamente por conservar el mismo dominio.
4. Una rotación incluye un objeto canónico con `schema`, `serverId`, secuencia
   nueva, `previousKeyId`, `newKeyId`, `newPublicKey`, `newFingerprint` y
   `notBefore`. La clave anterior firma
   `UTF8("JCHAT_SERVER_KEY_ROTATION_V1\n") || JCS(rotation)`; la clave nueva
   firma el siguiente descriptor. El consumidor comprueba ambas firmas y
   continuidad estricta de secuencia.
5. Si la clave anterior se perdió o fue comprometida, no existe rotación
   automática segura: requiere volver a fijar la huella mediante verificación
   fuera de banda. No aceptar una clave nueva solo por una respuesta DNS/TLS.

Una URL remota ingresada puede causar solicitudes salientes de Quarkus. La
implementación debe impedir SSRF: validar esquemas y destinos, bloquear loopback,
redes privadas y link-local para consultas federadas públicas, resolver y
revalidar DNS al conectar, limitar redirecciones (preferiblemente ninguna),
tiempos y tamaño de respuesta. Android también aplica límites de tamaño y
tiempo, y no envía credenciales hasta que el usuario acepte el servidor.

## 4. Alianzas y confianza

Una alianza es un acuerdo **directo entre dos `serverId`**, no una afirmación de
confianza global. El objeto canónico incluye `version`, `allianceId`, los dos
`serverId` ordenados, `sequence`, fechas, política de entrada/salida y
capacidades permitidas. Se firma el mismo objeto con ambas claves de servidor:

```text
UTF8("JCHAT_FEDERATION_ALLIANCE_V1\n") || JCS(alliance)
```

Ejemplo del objeto firmado:

```json
{
  "schema": "jchat.federation-alliance",
  "version": 1,
  "allianceId": "UUID",
  "sequence": 1,
  "servers": [
    {"serverId": "UUID menor", "keyId": "server-key-a"},
    {"serverId": "UUID mayor", "keyId": "server-key-b"}
  ],
  "issuedAt": "2026-01-01T00:00:00Z",
  "expiresAt": "2026-04-01T00:00:00Z",
  "capabilities": ["identity-resolution-v1"],
  "policy": {
    "inbound": "allowlist",
    "outbound": "allowlist",
    "relayEncryptedEnvelopes": false
  }
}
```

Los IDs se ordenan como UUID canónicos en minúsculas antes de calcular JCS.
`POST /api/federation/v1/alliances/proposals` recibe el objeto y la firma del
proponente; `POST /api/federation/v1/alliances/{allianceId}/accept` recibe el
hash del documento y la firma del otro participante. Una firma solo se guarda
después de verificarla contra la clave fijada del servidor que dice emitirla.
Las respuestas de `GET /api/federation/v1/alliances` incluyen el documento
canónico, ambas firmas, key IDs, estado local y fechas.

Un evento de suspensión/revocación usa un objeto canónico con `schema`,
`allianceId`, `sequence`, `type`, `issuerServerId`, `issuedAt` y `reasonCode`
(código enumerado, no texto libre), firmado como
`UTF8("JCHAT_FEDERATION_EVENT_V1\n") || JCS(event)`. Los eventos son
inmutables; `sequence` es estrictamente creciente por emisor. Los nuevos
estados se derivan de la evidencia firmada y el campo SQL `estado` es solo una
proyección consultable. Solo el mismo emisor puede firmar `RESUMED` para
revertir una suspensión propia; una revocación es definitiva y exige un nuevo
`allianceId`.

El estado `ACTIVE` exige dos firmas verificadas con claves pertenecientes a los
dos servidores y documentos vigentes. Una propuesta con solo una firma es
`PENDING`. Los cambios `SUSPENDED` y `REVOKED` son eventos canónicos firmados
por el servidor que los declara, ligados a `allianceId` y con secuencia
monótona; cualquiera de las partes puede suspender o revocar su propio
consentimiento. Una alianza revocada no se reactiva: se crea otra con nuevo ID.

Distinciones que Android debe preservar:

- **Conocido:** descriptor válido descargado; no implica conexión ni confianza.
- **Directo:** hay acuerdo bilateral activo y verificable con ese servidor.
- **Indirecto:** existe una cadena de alianzas directas verificadas; se muestra
  la ruta y no se presenta como alianza directa.
- **Confiable:** decisión explícita local del usuario, fijada a `serverId` y
  huella. No se hereda de una alianza ni de una ruta.
- **No confiable/bloqueado:** decisión local; bloqueado impide conectar o usar
  ese servidor como intermediario desde esa instalación.

El estado local del usuario se guarda en Android/Room y no en un campo global
del servidor. La confianza declarada por operadores se conserva separada de la
preferencia personal. Una alianza no concede acceso a identidades, preclaves,
presencia ni conversaciones privadas. Los intermediarios solo reciben
solicitudes autorizadas y paquetes cifrados.

Para una relación indirecta se conserva la lista ordenada de acuerdos y sus
firmas. Una afirmación remota sobre una ruta no basta. La cadena prueba
relaciones entre servidores, pero nunca confianza del usuario final.

## 5. Endpoints y contratos por componente

### Quarkus

Existentes:

- `POST /api/identities/bootstrap-challenges` y
  `POST /api/identities/bootstrap`: alta de registro local con prueba de
  posesión. Deben devolver el `identityRef` calculado por el servidor.
- `POST /api/identities/devices/requests`, `/proof` y `/approve`;
  `GET /api/identities/devices/requests` y `/devices`; revocación por
  `DELETE /api/identities/devices/{deviceId}`.
- `POST /api/identities/devices/{deviceId}/realtime-token`: token limitado a
  esta instancia.
- `GET /.well-known/jwks.json`: claves de firma JWT RS256; no es la clave de
  firma del descriptor.

Nuevos:

- `GET /.well-known/jchat/server.json`: descriptor firmado.
- `GET /api/identities/me`: identidad local, `identityRef` y dispositivos de
  la sesión autenticada. Respuesta mínima:

  ```json
  {
    "identityId": "UUID local",
    "identityRef": "jchat:identity:v1:ed25519-sha256:...",
    "identityPublicKey": "Base64URL(raw 32 bytes)",
    "devices": [{"deviceId": "UUID local", "status": "ACTIVE"}]
  }
  ```

- `GET /api/federation/v1/descriptor`: identidad firmada del servidor y solo
  los campos del perfil que su administrador marcó como públicos. La identidad
  técnica necesaria para verificar JChat siempre se incluye.
- `GET /api/federation/v1/servers` y `/alliances`: relaciones conocidas y
  acuerdos firmados, no preferencias personales del usuario; todavía no
  implementados.
- `POST /api/federation/v1/alliances/proposals`: registra solicitudes entrantes
  después de verificar el descriptor y la firma de la propuesta.
- `POST /api/federation/v1/alliances/{allianceId}/acceptance`: verifica y
  registra la firma de aceptación remitida por el otro servidor.
- `POST /api/federation/v1/alliances/{allianceId}/accept` y
  `POST /api/federation/v1/alliances/{allianceId}/events`: administración
  autenticada de acuerdos; todavía no implementados en esas rutas. La
  administración local está disponible en `/api/admin/federation/alliances`.
  La revocación firmada aún no se sincroniza con el servidor remoto.

El panel administrativo puede consultar un dominio por HTTPS y, si no está
disponible, por HTTP. Las firmas permiten verificar la identidad del servidor,
pero HTTP no cifra la conexión ni evita que un intermediario sustituya la
identidad durante el primer contacto. Se permiten direcciones privadas de LAN
para instalaciones autogestionadas; se bloquean direcciones loopback, link-local
y reservadas para reducir el riesgo de SSRF.

El descriptor debe declarar un `iss` único por instancia (recomendado: su
`canonicalOrigin`). El valor actual genérico `quarkus-java-native` debe
configurarse de forma única antes de desplegar más de una instancia. Los JWT
Realtime mantienen `sub=identidad_id` y `device_id` locales, añaden
`identity_ref`, y nunca se aceptan en otra instancia.

### Rust

El gateway valida el emisor/audiencia y el JWT de la instancia local. Para
federación futura, cada envelope entre servidores debe incluir `serverId`,
`identity_ref`, IDs locales solo dentro del ámbito del emisor, `messageId`,
expiración, audiencia destino y firma del nodo/origen. La autenticación de
conexión de cliente no sustituye la verificación de una alianza. El gateway
actual todavía no implementa descubrimiento ni transporte federado.

### Android

La app deriva `identityRef` localmente de la clave pública, compara con el
valor calculado por el servidor y conserva una fila por servidor con
`serverId`, origen, `identityId` local, `deviceId` local, emisor JWT y estado de
conexión. Las claves privadas quedan protegidas en el dispositivo. Cada
servidor tiene tokens y conexiones separados. Servidores, fijaciones de clave,
alianzas observadas y confianza del usuario se almacenan localmente; desconectar
no borra identidad ni historial local.

Modelos locales mínimos:

- `IdentityKeyReference`: clave pública, huella derivada e `identityRef`; la
  clave privada no es serializable ni parte de Room.
- `IdentityServerBinding`: `identityRef`, `serverId`, `identityId` local,
  `deviceId` local y referencia a la sesión/token protegido.
- `StoredServer`: `serverId`, origen canónico, descriptor/secuencia, expiración,
  clave fijada, auto-conectar y estado.
- `ServerTrustDecision`: `UNTRUSTED`, `TRUSTED` o `BLOCKED`, guardado por
  instalación y separado del estado de las alianzas.
- `AllianceObservation`: documento, firmas, estado verificado y ruta de
  servidores; los caminos indirectos se calculan y se muestran como tales.

Modelos del backend:

- `Identity`: registro local con clave pública y huella estable; el UUID no
  sale de su ámbito de servidor.
- `ServerInstance` y `ServerSigningKey`: identidad pública local, secuencia del
  descriptor y claves de firma/rotación. El material privado queda en un gestor
  de secretos.
- `FederationServer` y `FederationServerKey`: descriptor remoto verificado y
  cadena de claves fijadas.
- `FederationAlliance` y `FederationAllianceEvent`: acuerdo bilateral firmado,
  estado proyectado y eventos de suspensión/revocación firmados.

Modelos Rust equivalentes: `DiscoveryEnvelope`, `VerifiedServerIdentity`,
`KeyRotationLink` y `SignedAlliance`. Deben ser tipos validados tras comprobar
JCS, firma, expiración, secuencia y la clave fijada; no deben aceptar un objeto
JSON sin verificar como identidad confiable.

## 6. Modelo PostgreSQL y compatibilidad

El esquema ya tiene los elementos necesarios para distinguir identidad global y
local: `identidades.identidad_id` (UUID local), `clave_publica_identidad` y
`huella` (SHA-256), con unicidad **dentro de cada base de datos**. No se agrega
otro ID global redundante ni se cambia `auth_sessions`, los vínculos de cuenta
o las claves de dispositivos. Una base por servidor puede registrar el mismo
`identityRef` con un UUID local distinto.

El esquema actual de servidores no conserva historial/rotación de claves ni la
firma exacta del descriptor; `federacion_enlaces` tampoco prueba que ambas
partes firmaron un mismo acuerdo. La migración aditiva
`migracion_descubrimiento_federacion.sql` añade historial público de claves,
metadatos verificables del descriptor, acuerdos bilaterales firmados y eventos
firmados de suspensión/revocación. No almacena claves privadas.

`federacion_enlaces` se considera legado/no verificable; no se debe usar su
estado `ACTIVE` como prueba de confianza. `federacion_servidores.nivel_confianza`
es una política del operador local, no una preferencia del usuario. La
clasificación personal y bloqueos se mantienen en Android.

Aplicar la nueva migración después de
`migracion_identidad_dispositivos.sql`. Antes de desplegar Quarkus, revisar el
dominio y los IDs de instancia locales. No se ejecutó el SQL contra PostgreSQL
en este entorno.
