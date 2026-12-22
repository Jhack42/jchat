# Aplicación Android de JChat

Este módulo contiene el cliente Android de JChat. Está construido con Kotlin,
Jetpack Compose, AndroidX Navigation y Material 3. El proyecto Gradle está en
esta carpeta y el módulo instalable se encuentra en `app/`.

## Qué incluye

- Pantallas Compose para chats, contactos, llamadas, ajustes, perfil y
  administración de servidores.
- Inicio de sesión con correo y contraseña contra la API móvil de Quarkus.
- Registro móvil con correo y contraseña, aviso explícito del estado del correo
  de verificación y confirmación de cuenta en la instancia que generó el enlace.
- Enlaces Android verificados para `/verify-email` en `youtube.jakdev.com` y
  `jchat.jakdev.com`. Se puede declarar un host adicional al compilar con
  `-PjchatAppLinkHost=dominio.example`; cada instancia debe servir
  `/.well-known/assetlinks.json` con la huella SHA-256 del certificado de
  producción. Los dominios no incluidos en el APK continúan en la página web;
  Android no permite asociar automáticamente una app con cualquier dominio
  introducido después de instalarla.
- Centro de actualizaciones Android conectado a GitHub Releases. Comprueba la
  última versión al abrir Actualizaciones y mediante WorkManager (al iniciar y
  cada 24 horas), descarga el APK desde GitHub, valida el SHA-256 publicado por
  la API y entrega la instalación al instalador de Android. La instalación
  requiere confirmación del usuario y que las versiones estén firmadas con el
  mismo certificado; no es una actualización silenciosa.

El módulo no define una firma de release ni incluye un certificado de
producción. La huella que se publica en `assetlinks.json` debe obtenerse del
certificado real con el que se firme el APK/AAB; no uses la huella de depuración
para una versión de producción.
- Inicio de sesión con Google mediante Credential Manager: la app obtiene un
  Google ID token y lo entrega al endpoint móvil de JChat; las credenciales del
  servidor no se incluyen en el APK.
- Configuración de varias direcciones de servidor, selección de una instancia
  guardada y detección de la dirección del backend.
- Cuando cambia el dominio de una instancia, la app conserva las cuentas y
  sesiones guardadas si el nuevo servidor acepta el token existente. Valida la
  sesión contra el nuevo origen y migra también las referencias locales de
  servidor y cuenta. Si el nuevo servidor rechaza la sesión, solicita iniciar
  sesión nuevamente.
- Varias cuentas por servidor, con selección de la cuenta activa y opción de
  quitar sesiones guardadas en este dispositivo. Cada token se cifra con
  AES-GCM usando una clave de Android Keystore; quitar una cuenta no elimina la
  cuenta del servidor. Las conversaciones locales también se separan por
  cuenta al cambiar de sesión.
- Indicador de conectividad. Si el backend deja de responder y hay una sesión
  local, la app conserva la pantalla autenticada en lugar de volver al login.
- Al reconectar, la app valida la sesión guardada contra esa instancia y cuenta;
  si el servidor la rechaza, borra solo el token local y solicita iniciar sesión
  otra vez, conservando la cuenta y sus datos locales.
- Búsqueda exacta de cuentas verificadas por correo en el servidor conectado.
- Inicio de una conversación directa local desde un resultado de búsqueda.
- Envío y recepción de imágenes JPEG en conversaciones mediante el selector
  del sistema; las imágenes se reducen para ajustarse al límite actual de
  mensajes Realtime y se guardan dentro del almacenamiento SQLCipher local.
- Barra de escritura tipo cápsula con panel de adjuntos y selector de emojis,
  GIF y stickers. Se pueden importar imágenes como stickers PNG estáticos,
  recortados al centro y reducidos para enviarse por Realtime, además de
  importar GIF animados desde el dispositivo; la galería de imágenes sigue
  enviando JPEG.
- Eliminación de mensajes en conversaciones directas desde el menú de pulsación
  prolongada: «Eliminar para mí» solo borra la copia local y «Eliminar para
  todos» reemplaza el contenido en dispositivos conectados durante las primeras
  60 horas. Rust retransmite un evento efímero por el WebSocket; Quarkus y
  PostgreSQL no guardan mensajes ni eventos de eliminación. Si el destinatario
  está desconectado, el servidor no conserva la solicitud y no se puede prometer
  su entrega posterior. El mensaje local del remitente solo se marca eliminado
  después de recibir la confirmación de aplicación del dispositivo destinatario;
  el diagnóstico está disponible en Modo de desarrollo.
- La biblioteca inicial de stickers usa el paquete local «Mis stickers».
  Archivos y referencias de mensajes se guardan bajo almacenamiento privado,
  separados por servidor y cuenta; SQLCipher conserva solo metadatos y rutas.
  Los stickers enviados se verifican por tamaño, dimensiones y SHA-256 y se
  guardan localmente al recibirlos. No se agregan endpoints ni tablas de servidor.
- Los GIF importados se validan y limitan según el máximo del payload Realtime,
  se guardan como archivos privados separados por servidor y cuenta y se
  reproducen animados en el chat con Coil. SQLCipher conserva metadatos y rutas;
  no se agregan endpoints ni tablas de servidor. El selector usa esta biblioteca
  local; no incluye un catálogo de búsqueda remoto.
- Envío de archivos arbitrarios (incluidos MP4, PDF, ZIP y APK) por fragmentos
  binarios Realtime de 256 KiB, con hasta cuatro fragmentos en vuelo, SHA-256,
  progreso, cancelación y reanudación. Los bytes se leen/escriben por flujo y
  permanecen en almacenamiento privado del dispositivo; SQLCipher guarda solo
  metadatos y progreso. No se crean colas de archivos en Rust ni se cambia la
  política `NONE`: el destinatario debe estar conectado para transferir. Cada
  conversación puede preferir el original, comprimir videos antes de enviar o
  preguntar al adjuntar. La compresión usa Media3 Transformer y genera MP4
  H.264/AAC de hasta 720p; solo se envía si el resultado es menor que el original.
- Audio MP3 mediante el mismo motor fragmentado, con selección SAF, validación
  de pista `audio/mpeg`, metadatos y SHA-256 en streaming. Cada conversación
  permite enviar el original, empaquetarlo en ZIP sin recodificarlo o preguntar
  cada vez; ZIP no reduce sustancialmente un MP3. Media3 ExoPlayer ofrece
  reproducción local, controles multimedia y exportación. Los archivos se guardan
  en almacenamiento privado por servidor, cuenta y conversación; SQLCipher guarda
  metadatos, rutas y progreso, no los bytes del audio. La galería permite revisar
  audios enviados y recibidos y eliminar copias solo de este dispositivo.
- Galería por conversación con filtros de fotos, videos, audio, documentos y enlaces.
  Al adjuntar, permite seleccionar hasta diez fotos y videos, revisar la selección
  y escribir un comentario antes del envío. Los adjuntos se envían individualmente
  y el comentario como mensaje de texto junto a ellos. Los archivos multimedia y
  documentos recibidos se muestran desde su copia privada local. Las fotos y videos
  se abren en un visor continuo a pantalla completa: se navega horizontalmente por
  la secuencia cronológica combinada de fotos, stickers, GIF y videos locales,
  empezando en el elemento elegido. Permite ampliar imágenes y reproducir videos
  con pausa, progreso y velocidad. Los videos nuevos conservan la fecha de origen
  en el evento de transferencia; transferencias antiguas sin esa marca usan la
  fecha local registrada.
- Administración de almacenamiento por conversación: ordena imágenes locales
  por tamaño o fecha y permite eliminar mensajes con imágenes seleccionados,
  solo de este dispositivo y tras confirmación. Las copias de otros participantes
  no se eliminan.
- En una conversación, mantén presionado un mensaje para seleccionar varios,
  copiarlos o eliminarlos en grupo. La eliminación para todos se ofrece solo
  cuando todos los mensajes seleccionados son propios y cumplen el límite vigente;
  la eliminación local solo los quita de este dispositivo.
- Pantalla local de información por conversación, preferencias guardadas de
  notificaciones/sonido/vibración. El modo de cifrado por mensaje se oculta en
  el chat normal y puede mostrarse desde el modo de desarrollo.
- Pantalla Mi perfil con los datos guardados localmente y una foto opcional que
  se selecciona con Android Photo Picker. El JPEG optimizado y su miniatura se
  guardan bajo `files/profile/`; SQLCipher almacena únicamente rutas locales.
  No se solicitan permisos generales de almacenamiento. Si el usuario autoriza
  identidades, el JPEG optimizado se transfiere bajo demanda por el WebSocket
  Realtime con TLS_ONLY; Rust lo retransmite en memoria, sin guardarlo, y
  Quarkus no recibe la imagen. E2EE no está habilitado.
- Sincronización opcional de metadatos de perfil: manifiestos versionados,
  SHA-256 y firmas Ed25519; el usuario debe activar TLS_ONLY y autorizar
  explícitamente identidades. Las copias recibidas se verifican y guardan
  localmente; las políticas y manifiestos se conservan en SQLCipher. Rust
  mantiene solo metadatos y solicitudes temporales en memoria.
- Tema claro/oscuro y colores dinámicos.
- Conexión Realtime en primer y segundo plano mediante un único cliente
  propiedad del servicio foreground. La notificación persistente refleja si el
  socket está conectado, conectando o reintentando; cerrar o quitar la actividad
  de Recientes no cierra deliberadamente el socket. Los reintentos usan backoff
  exponencial con jitter y vuelven al intervalo inicial después de una conexión
  estable. Al cerrar sesión o cambiar de servidor, el servicio se detiene.
- Notificaciones FCM opcionales como señal de recuperación. El token se registra
  en Quarkus asociado a la sesión y dispositivo autorizado. FCM transporta solo
  identificadores técnicos; si el servicio foreground no está activo, Android
  intenta iniciarlo y WorkManager queda como alternativa cuando Android bloquea
  ese inicio. Los mensajes recibidos con la app en segundo plano se guardan en
  el almacenamiento local y se confirman por el socket; las notificaciones se
  agrupan por servidor, cuenta y conversación, y se cancelan al leer el chat o
  desactivar sus avisos. Si la app está visible, no se muestra una notificación
  del sistema. Los mensajes E2EE conservan una vista previa genérica.

Para habilitar FCM, coloca el archivo generado por Firebase en
`app/app/google-services.json` (junto al `build.gradle.kts` del módulo Android)
y usa un proyecto cuya app Android tenga el identificador `com.example.jchat`.
El archivo debe estar presente al compilar: si falta, `FCM_ENABLED` queda en
`false`, no se registra ningún token y no pueden llegar notificaciones remotas.
El estado se informa en Logcat con la etiqueta `JChatPush`. Sin la configuración,
la app compila y funciona sin push. En Android 13+, JChat solicita permiso de
notificaciones para mostrar el estado persistente del servicio y los avisos de
mensajes; denegarlo no detiene la conexión, pero Android puede no mostrar la
notificación en el panel habitual.
La pantalla Ajustes > Notificaciones muestra el estado de FCM, permiso y canal,
además de un historial local por etapas: recepción FCM, recuperación del mensaje
y resultado de publicación. También busca avisos de JChat que sigan activos en
Android y mensajes entrantes no leídos en el almacenamiento local. Android no
permite consultar desde esta pantalla avisos que ya fueron descartados. El
botón de prueba publica avisos locales usando conversaciones con mensajes no
leídos, sin probar el transporte FCM. El historial no guarda tokens ni contenido
del chat; se puede copiar o limpiar.
Android puede suspender o terminar procesos por batería, restricciones del
fabricante, falta de red o “Forzar detención”. JChat no puede garantizar que el
socket siga vivo ni que FCM llegue durante una detención forzada; al abrir la
app, el servicio restablece la conexión y sincroniza los mensajes que Rust aún
pueda entregar conforme a `NONE` o `RAM`. El FCM de datos no incluye texto ni
contenido E2EE. Tras recibir mensajes, Android actualiza el estilo de mensajería
y el resumen agrupado. Al tocar una notificación, la app abre la conversación
correspondiente. Para probar FCM, usa la app en segundo plano, permiso concedido
y el canal «Mensajes» habilitado en los ajustes de Android.

La lista de servidores permite guardar y seleccionar instancias, pero **no
mantiene conexiones simultáneas a todas ellas**.

## Almacenamiento local cifrado

La app usa SQLCipher para `jchat-local.db`. Al primer arranque genera una clave
aleatoria de 256 bits y la protege con AES-GCM bajo Android Keystore. SQLCipher
abre la base con esa clave; la aplicación no sustituye errores de apertura por
una base SQLite sin cifrar. La base incluye estructuras locales para:

- servidores, cuentas y contactos;
- conversaciones directas o grupales y sus participantes;
- mensajes, contenido legible localmente, sobres y modo de cifrado por mensaje;
- estado de entrega y paquetes pendientes para futuros reintentos;
- estado de proveedores de cifrado E2EE;
- preferencia E2EE y ajustes de notificación por conversación;
- reglas locales de autorización y bloqueo de llamadas, aisladas por servidor,
  cuenta e identidad.

Los mensajes locales se consultan desde SQLCipher para las pantallas de chats y
conversación. La clave envuelta y los archivos de base de datos se excluyen de
las copias de seguridad de Android: no es posible restaurar esa base en otro
dispositivo sin su clave original. Borrar los datos o desinstalar la app elimina
el acceso a los chats locales.

Las reglas de llamadas se guardan en la misma base SQLCipher. Si no existe una
regla de autorización, la invitación se rechaza; el bloqueo elimina cualquier
autorización anterior y desbloquear no la restaura. Son reglas locales a este
dispositivo: no se sincronizan entre dispositivos ni se envían a Quarkus,
PostgreSQL o Rust.
Las notificaciones de llamada (por ejemplo, llamada perdida) aún no se generan
como mensajes; cuando se implementen deberán usar el pipeline de mensajes y la
política de persistencia activa, que actualmente es `NONE`.

## Llamadas de voz — estado de integración

Las invitaciones y la señalización usan el WebSocket Realtime existente; Rust
mantiene temporalmente el estado de cada llamada en RAM. Android tiene una capa
`CallManager`/`WebRtcClient` para voz, permisos de micrófono, SDP, candidatos
ICE, mute/altavoz, detección de cambios de red y reinicio ICE. El audio viaja
por WebRTC con DTLS-SRTP; esto cifra el transporte, pero no equivale a E2EE.
SDP y candidatos ICE se mantienen en memoria, no se escriben en la base local y
JChat no los registra deliberadamente en sus logs.

Para llamadas de voz entrantes, Rust conserva la invitación y su vencimiento
solo en RAM. Si el dispositivo no tiene WebSocket activo, Rust consulta a
Quarkus por sus dispositivos con FCM registrado y solicita un push de prioridad
alta con metadatos mínimos (IDs y vencimiento, nunca SDP, ICE ni contenido de
audio). Al reconectar, Rust vuelve a entregar la invitación autenticada desde
su registro temporal. Quarkus valida la vinculación activa del dispositivo y
envía el push sin guardar el estado de la llamada.

Android muestra una notificación de llamada entrante y, al recibir una invitación
autorizada, inicia el servicio foreground para conservar la sesión de timbrado
aunque la pantalla se bloquee. Al aceptar o iniciar la llamada, el servicio
actualiza sus tipos foreground a teléfono/micrófono e integra la sesión con
Core-Telecom. El WebSocket Realtime sigue siendo la señalización directa con
Rust. Con JChat visible, el tono de llamada se reproduce en bucle sin duplicar la
notificación FCM; si la llamada se cancela o responde, se detiene el timbrado y
se descartan también los avisos push retrasados. Se puede rechazar o colgar desde
la notificación incluso con el teléfono bloqueado. La entrega en segundo plano
depende de FCM, los permisos y las políticas de Android. Al colgar, el emisor
espera el ACK de terminación del dispositivo receptor; si no llega en 12 segundos,
la pantalla conserva un diagnóstico copiable en vez de cerrar como si el otro
dispositivo hubiera dejado de sonar. No se garantiza después de «Forzar detención»;
el acceso a pantalla
completa puede estar restringido y, en ese caso, Android muestra la notificación
normal. Si una llamada entrante termina sin responder, el chat del destinatario
registra localmente una tarjeta «Llamada perdida» con una acción para copiar el
diagnóstico de ese dispositivo; el diagnóstico no se envía al otro participante.
JChat todavía no soporta poner una llamada en espera: si Telecom solicita
esa transición, la llamada se finaliza para evitar transmitir audio mientras
Android la considera inactiva.

La configuración actual usa STUN público y no incluye TURN, por lo que la
conexión directa no está garantizada en redes con NAT/firewalls restrictivos.
Las videollamadas y las pruebas entre dispositivos físicos siguen pendientes;
por ello, la voz aún no se certifica como funcional en producción.
`call_connected` es un reporte autenticado del cliente: Rust valida
participantes y transición, pero no puede verificar el estado real del
PeerConnection remoto.
Durante una llamada activa o terminada, la pantalla incluye «Copiar diagnóstico
de la llamada». El texto registra estados, eventos de señalización, errores
Realtime, permisos de micrófono, estados ICE/WebRTC y la configuración de STUN/
TURN sin incluir credenciales, tokens ni el contenido SDP. Permite identificar
si el rechazo fue local, de permisos, de autorización o provino del servidor.
Los rechazos automáticos del destinatario ya incluyen un código específico:
permiso inexistente, permiso retirado, identidad bloqueada, identidad o
dispositivo receptor incorrecto, invitación expirada o fallo al verificar el
permiso local. Este código aparece como `reason` en el diagnóstico copiado.
Si Rust responde `call_recipient_offline`, Android conserva la invitación activa
y reintenta enviarla cada 2 segundos durante una ventana de 30 segundos. Así se
permite que el destinatario vuelva a conectarse sin obligar al usuario a iniciar
otra llamada desde cero. Si vuelve a quedar inactivo hasta el final de la
ventana, la llamada termina con un diagnóstico de que no se logró recuperar la
conexión. Cargar la regla local de permiso sigue siendo independiente: ambos
dispositivos deben autorizarse antes de aceptar llamadas.
Después de finalizar una llamada, la pantalla permite cerrar o iniciar otra
llamada con «Llamar de nuevo» (solo en la parte que inició la llamada).
Android ignora ofertas, respuestas y errores tardíos asociados a una llamada ya
terminada para evitar reinicios ICE o errores `call_not_found` posteriores.
La pantalla de llamada inicia la conexión automáticamente al pulsar el icono
de llamada desde el chat. Responder aparece en verde y rechazar o colgar en rojo.
Mientras exista una sesión autenticada, Android mantiene un servicio en primer
plano con una notificación permanente de «JChat conectado» y el WebSocket Realtime
sigue intentando reconectar en segundo plano. Android puede suspender o cerrar
el proceso por optimización de batería, límite de memoria o cierre forzado;
en esos casos el usuario debe excluir JChat de las optimizaciones de batería.

## Estado de mensajería y límites

La pantalla de conversación guarda los mensajes localmente y los transmite
mediante el WebSocket autenticado de Realtime. Antes de enviar, Android resuelve
la identidad y el dispositivo activo del destinatario mediante Quarkus. La ruta
se guarda al crear la conversación y también se sincroniza al conectar Realtime,
para que los mensajes entrantes puedan asociarse aunque el usuario local nunca
haya enviado primero. La ruta se vuelve a consultar en cada conexión y antes
de enviar, para reemplazar identificadores antiguos después de reinstalar o
recrear una identidad. El
gateway reenvía el sobre opaco y devuelve ACKs de aceptación y entrega. Android
espera el ACK de aceptación durante 10 segundos: si el destinatario está desconectado
conserva el mensaje en `PENDING`; Rust avisa cuando ese destinatario vuelve y Android
reintenta automáticamente la cola local. Si no recibe respuesta, lo reintenta después
de reconectar. Android envía también un evento `read` cuando el mensaje se muestra
en la conversación.
La política efectiva se consulta a Quarkus y se muestra como configuración
global del servidor; Android no permite cambiarla localmente por conversación.
Los mensajes usan `client_created_at` y `sender_sequence` por dispositivo y
conversación. Los reintentos conservan ambos valores y `message_id`; la recepción
deduplica por identificador y ordena con el comparador compartido.
En Ajustes → Modo de desarrollo se pueden activar herramientas de diagnóstico
por sección. En Chats, los controles para copiar el diagnóstico interno de un
mensaje (identificador, estado, detalle del resultado, ruta del destinatario y
estado devuelto por Rust) y mostrar su modo de cifrado se configuran por
separado; ambos están ocultos mientras el modo de desarrollo está desactivado.
El diagnóstico se guarda cifrado junto al mensaje y no incluye el contenido ni
tokens. La pantalla de información muestra `NONE` o `RAM` como política efectiva
del servidor; `POSTGRESQL` permanece reservado y deshabilitado.
El estado local usa `PENDING`, `SENDING`, `QUEUED`, `SENT`, `DELIVERED` y
`FAILED`; la fecha de lectura
convierte los dos checks grises en verdes. El E2EE todavía no está integrado:
el payload actual contiene bytes UTF-8 codificados en base64url, no cifrado E2EE.
Mientras hay una sesión activa, Android mantiene el WebSocket para presencia,
mensajería y ACKs; requiere una identidad vinculada y una sesión asociada a un
dispositivo autorizado.
En Ajustes → Servidor se muestran por separado la conexión autenticada con
Quarkus y el estado real del WebSocket con Rust, además de `server_id`,
`user_id`, `session_id`, `identity_ref`, `identity_id`, `device_id` e
`identity_key_id`. `identity_key_id` se lee del almacén local cifrado;
`device_ref` todavía no está implementado y se identifica como pendiente. El
icono de copiar genera un diagnóstico con los errores y códigos HTTP observados
en tiempo real, redactando tokens. Si no hay identidad vinculada, la pantalla
lo indica y permite abrir Identidad y recuperación para configurarla; no crea
claves permanentes silenciosamente. Los identificadores locales del servidor
los asigna Quarkus.

Cuando se activa la opción correspondiente del modo de desarrollo, el chat
muestra el modo de cifrado registrado en cada mensaje, no una confirmación de
cifrado efectivo. Actualmente, MLS solo existe en `poc/mls-android` y no se
integra aquí; el E2EE está desactivado y no puede habilitarse como función. La
pantalla de información lo señala y explica que TLS y SQLCipher no sustituyen
E2EE.

Si se desinstala la app, las claves privadas locales se eliminan junto con la
base cifrada. La identidad sigue existiendo en el servidor, pero la sesión nueva
no puede vincularse automáticamente a un dispositivo. En Identidad y
recuperación, el usuario puede generar una nueva clave de dispositivo, solicitar
su autorización y aprobarla desde otro dispositivo que conserve sus claves.
La aprobación crea una ruta segura para vincular la nueva sesión sin crear una
segunda identidad ni recuperar la clave privada perdida.

Al iniciar sesión, la app crea automáticamente la identidad Ed25519 si falta y,
cuando este dispositivo tiene las claves necesarias, inicia el registro de una
Recovery Key compacta `JCR1`, derivada de 256 bits aleatorios y protegida por
checksum. El usuario puede copiarla o guardarla como archivo `.jchat` sin cifrar;
antes de registrarla, pega la clave completa o importa ese archivo. La app valida
el formato y deriva localmente la clave pública para comprobar que coincide con
la clave generada; solo la clave pública, desafíos de un solo uso y eventos
firmados llegan a Quarkus. El archivo contiene únicamente la clave JCR1, cuyo
prefijo identifica la versión del formato. El formato
JCR1 codifica la misma entropía que la frase BIP39 anterior y conserva la
derivación Argon2id v1 y el protocolo de servidor v1. Las pruebas JVM verifican
que ambos formatos derivan la misma clave pública. La Recovery Key no es una
credencial de inicio de sesión y la app aún no ofrece restaurar una identidad
perdida con ella. En Ajustes → Identidad y recuperación también se puede
gestionar o revocar la Recovery Key. La clave privada local de
identidad/dispositivo se guarda en SQLCipher, cuya clave está envuelta con
Android Keystore. Esta fase no implementa rotación de claves ni la incorporación
de una identidad ya existente a otro servidor. El cambio
PostgreSQL es manual y está documentado en
`../backend/doc/migracion_identity_recovery_key.sql`; no se aplica al arrancar.
Si una operación falla, esa pantalla permite copiar su diagnóstico HTTP y la
respuesta del servidor; los tokens se redactan antes de copiarlos.

Los ajustes de notificación por conversación se guardan localmente y controlan
las notificaciones FCM de ese chat. Las imágenes de galería se convierten a
JPEG y se limitan a 190 KiB. Los stickers PNG conservan transparencia y su
envoltura se limita para que la cadena Base64URL no supere 262.144 caracteres,
el máximo predeterminado del payload Realtime; un servidor con un límite menor
puede rechazar el envío. Los GIF admiten hasta 10 MiB por archivo y su payload
Base64URL hasta 14 MiB; el gateway Realtime también usa 14 MiB por defecto.
Si el despliegue configura `REALTIME_MAX_MESSAGE_BYTES`, debe permitir al menos
14.680.064 bytes. Los GIF se limitan además a 1280 × 1280 píxeles. Imágenes,
stickers y GIF usan el transporte actual, que aún no tiene E2EE: no envíes
contenido sensible esperando cifrado de extremo a extremo.
Los archivos grandes usan un protocolo separado de frames binarios; el límite
`REALTIME_MAX_MESSAGE_BYTES` no limita el tamaño total del archivo. El gateway
acepta hasta 3 GiB por defecto (`REALTIME_MAX_FILE_SIZE_BYTES`) y exige que el
tamaño de fragmento configurado en Android coincida con
`REALTIME_FILE_CHUNK_SIZE_BYTES` (256 KiB por defecto). El progreso de
transferencia se guarda en ambos dispositivos y los fragmentos se confirman
después de escribirse y verificarse localmente. Rust conserva solo metadatos
temporales para retransmitirlos; no guarda archivos ni fragmentos. Si se reinicia
Rust, los dispositivos vuelven a negociar la transferencia. La compresión de
video es una etapa independiente y no altera el archivo original. El transporte
no ofrece E2EE; usa TLS/WSS y el gateway puede leer los bytes.
Los MP3 y sus ZIP usan exactamente este protocolo y el mismo límite de 3 GiB; no
hay endpoints de subida ni almacenamiento de archivos en Quarkus, PostgreSQL o
Realtime. En particular, el MP3 no se protege mediante E2EE.
Los stickers animados, favoritos y administración avanzada de paquetes aún no
están implementados. La sección de enlaces se deriva del texto local:

- incorporación de una identidad portable ya existente a otro servidor;
- envío, recepción, ACK y sincronización de mensajes mediante Realtime;
- APIs de conversación/destinatarios en Quarkus y entrega pendiente duradera;
- conexiones WebSocket simultáneas a varios servidores;
- alta y administración funcional de grupos;
- WebRTC de voz: integración de audio y señalización implementada, pendiente de
  validación real en dos dispositivos y de TURN/segundo plano; videollamadas
  todavía pendientes. Los permisos y bloqueos locales permanecen en SQLCipher;
- sincronización del perfil, privacidad y preferencias de notificaciones.

La tabla de paquetes pendientes no envía ni reintenta mensajes por sí sola.
NGINX enruta las llamadas de la app a `/bak/api/` hacia Quarkus, quitando
`/bak` y preservando el encabezado de autorización; `/ws` llega al gateway
Realtime. Android no usa las rutas web `/api/...` de Next.js. Para producción,
el origen público debe usar HTTPS/WSS (por ejemplo, con Cloudflare Tunnel
delante del NGINX documentado).

## Requisitos y configuración

- Android Studio con Android SDK 36.1.
- JDK compatible con Android Gradle Plugin 9.0.1.
- Android 10 (API 29) o posterior.
- Un backend Quarkus accesible desde el emulador o dispositivo.

La URL del servidor se configura con la propiedad Gradle `jchatBackendUrl`.
El repositorio de GitHub para actualizaciones se puede cambiar al compilar con
`-PjchatGithubOwner=ORGANIZACION -PjchatGithubRepository=REPOSITORIO`; los valores
predeterminados apuntan a `Jhack42/jchat`. Cada release debe tener un tag con
versión semántica (`v1.0.1`) y un APK, idealmente llamado `jchat-release.apk`.
La API de GitHub debe exponer el digest SHA-256 del asset; si no está disponible,
JChat bloquea la instalación. Incrementa `versionCode` y conserva el certificado
de firma de producción en todas las publicaciones. Tras instalar, Android
conserva los datos de la app; la app nunca borra la base SQLCipher durante este
flujo.
Debe apuntar al origen de NGINX para que tanto `/bak/api/` como el WebSocket
`/ws` lleguen a sus servicios. El valor predeterminado es
`http://10.0.2.2:8080` (NGINX en la computadora anfitriona desde el emulador).
Para un dispositivo físico, usa la IP LAN del equipo que ejecuta NGINX:

```powershell
Set-Location app
.\gradlew.bat :app:assembleDebug "-PjchatBackendUrl=http://<IP-DE-NGINX>:8080"
```

En Linux:

```bash
cd app
./gradlew :app:assembleDebug -PjchatBackendUrl=http://<IP-DE-NGINX>:8080
```

En Ajustes → Servidor, configura ese mismo origen; no uses el puerto directo de
Quarkus (`9016`) ni el de Rust (`9020`). En producción, usa el dominio HTTPS de
NGINX; la app usará WSS automáticamente. El permiso de red está declarado en
`app/src/main/AndroidManifest.xml`.

El backend debe tener habilitado Google para que la app muestre el acceso
correspondiente. Configura OAuth y las credenciales según
[`../backend/README.md`](../backend/README.md). La app Android no está sujeta a
CORS, pero sí necesita conectividad de red y un certificado válido en
producción. Configura CORS para los orígenes web que accedan al backend.

## Compilar y probar

Desde esta carpeta:

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
```

El APK queda en `app/build/outputs/apk/debug/app-debug.apk`.

La prueba instrumental de SQLCipher comprueba que los mensajes sobrevivan al
reabrir la base y que el contenido no aparezca en claro en los archivos de la
base. Requiere un emulador o dispositivo conectado:

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest
```

## Estructura principal

```text
app/src/main/java/com/example/jchat/
  core/navigation/       Navegación, estado global y control de conexión
  data/auth/             API, servidores, inicio de sesión y almacenamiento de tokens
  data/local/            Base SQLCipher y modelos persistidos
  data/settings/         Preferencias visuales
  features/auth/         Login móvil y selección de servidor
  features/conversation/ Lectura de mensajes locales
  features/              Chats, contactos, llamadas y ajustes
```