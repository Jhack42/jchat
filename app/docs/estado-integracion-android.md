# Estado de integración Android

## Plantilla revisada

La app Android está en `app/app`, con paquete `com.example.jchat`, Compose y
Material 3. La navegación actual vive en `core/navigation/JChatApp.kt`; el
estado de muestra se concentra en `AppViewModel` y `data/mock/MockData.kt`.
Chats, contactos, llamadas, ajustes y conversaciones presentan datos locales de
demostración. Se deben conservar sus pantallas, tema y navegación al sustituir
los mocks.

La configuración solo incluye Compose, Navigation, Lifecycle y Coroutines. No
hay permiso `INTERNET` en el manifiesto ni dependencias/implementaciones de
Room, cliente HTTP, WebSocket, almacenamiento seguro o criptografía de
identidad. Las pruebas actuales son las pruebas de plantilla de JUnit.

Verificación de línea base: `:app:testDebugUnitTest` y `:app:assembleDebug`
terminaron correctamente.

## Contratos disponibles en el backend actual

### Cuenta / sesión móvil

- `POST /api/mobile/auth/login`: correo y contraseña; responde `user` y `token`.
- `POST /api/mobile/auth/google`: `id_token`; responde `user` y `token`.
- `GET /api/mobile/auth/check`: comprueba la sesión Bearer.
- `POST /api/mobile/auth/logout`: revoca la sesión Bearer.
- `POST /api/mobile/auth/resend-verification`: reenvía verificación.
- Registro y recuperación existen bajo `/api/auth/*`, pero no tienen un flujo
  móvil diferenciado en el contrato revisado.

La app permite elegir el servidor en **Ajustes → Servidor** o desde la pantalla
de acceso a la cuenta. Acepta direcciones `http://` y `https://`, dominios,
direcciones IP y puertos; el servidor elegido se guarda en el dispositivo.
Al cambiarlo se borra el token móvil local porque la sesión pertenece a la
instancia anterior. El token se cifra con una clave AES-GCM no exportable del
Android Keystore. Para conexiones públicas se recomienda HTTPS; HTTP queda
disponible para instancias locales o redes de confianza.

El flujo de vinculación web implementado usa `POST /api/auth/qr/start`,
`POST /api/mobile/auth/qr/details`, `POST /api/mobile/auth/qr/approve`,
`POST /api/auth/qr/status` y `POST /api/auth/qr/exchange`. La app verifica el
dispositivo que solicita acceso y exige confirmación explícita antes de
aprobar; los códigos expiran en dos minutos y se consumen una sola vez. Las
sesiones se administran en `/api/mobile/auth/linked-devices`.

### Identidad y dispositivos

Con una sesión móvil verificada, el backend expone:

- `POST /api/identities/bootstrap-challenges` y `POST /api/identities/bootstrap`.
- `POST /api/identities/devices/requests`, `/proof` y `/approve`.
- `GET /api/identities/devices/requests` y `GET /api/identities/devices`.
- `POST /api/identities/devices/{deviceId}/realtime-token`.
- `DELETE /api/identities/devices/{deviceId}`.
- `GET /.well-known/jwks.json`.

El contrato de firmas Ed25519, codificación Base64URL y claims RS256 se detalla
en [`../../backend/doc/contrato-identidad-realtime.md`](../../backend/doc/contrato-identidad-realtime.md).
La identidad global y el descubrimiento firmado se definen en
[`../../backend/doc/protocolo-identidad-portable-y-descubrimiento.md`](../../backend/doc/protocolo-identidad-portable-y-descubrimiento.md).

### Realtime

El gateway actual ofrece `GET /health/live`, `GET /health/ready` y `/ws`.
Valida JWT RS256, acepta `Authorization: Bearer` y entrega eventos cifrados
efímeramente a dispositivos conectados. Es de un solo nodo; no hay buzón offline,
NATS, Redis, federación ni descubrimiento de servidores.

## Contratos que faltan para cumplir el modelo federado

1. **Descubrimiento verificable:** el contrato define descriptor firmado,
   rotación y fijación de claves, pero `/.well-known/jchat/server.json` aún no
   está implementado. Un dominio por sí solo no autentica al servidor.
2. **Identidad portable:** las tablas guardan clave pública y huella únicas por
   base local, y el alta existente permite volver a probar la misma clave en
   otra instancia. Hace falta devolver `identityRef` y exponer
   `GET /api/identities/me`; el UUID sigue siendo local. La autorización global
   de dispositivos secundarios no está resuelta.
3. **Federación y confianza:** el protocolo define alianzas bilaterales
   verificables y distingue relaciones directas/indirectas, pero sus endpoints
   aún no están implementados. No se deben representar alianzas inexistentes
   con datos simulados.
4. **Descubrimiento de contactos y preclaves:** búsqueda por identidad y
   publicación/consulta de claves públicas para establecer E2EE.
5. **Entrega federada:** protocolo de transporte entre nodos/servidores,
   autorización de rutas y política explícita para destinatarios offline.
6. **E2EE de cliente:** elegir e integrar una implementación mantenida de
   Signal/MLS; el WebSocket existente solo transporta paquetes y no implementa
   cifrado de conversaciones.

## Secuencia recomendada

1. Implementar en Quarkus los contratos definidos de descriptor, identidad
   local/global y alianzas firmadas.
2. Implementar generación/almacenamiento local de claves y el flujo de cuenta,
   bootstrap y dispositivos contra los endpoints existentes.
3. Incorporar persistencia local Room y servidores confiables una vez definido
   el contrato de descubrimiento.
4. Implementar conexiones WebSocket independientes por servidor.
5. Integrar E2EE y, cuando exista protocolo de federación, la entrega entre
   instancias.

La app debe distinguir en UI las capacidades implementadas de las propuestas y
no mostrar estados de servidor, alianzas o mensajes como reales si no proceden
de un endpoint verificado.
