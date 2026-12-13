# Aplicación Android de JChat

Este módulo contiene el cliente Android de JChat. Está construido con Kotlin,
Jetpack Compose, AndroidX Navigation y Material 3. El proyecto Gradle está en
esta carpeta y el módulo instalable se encuentra en `app/`.

## Qué incluye

- Pantallas Compose para chats, contactos, llamadas, ajustes, perfil y
  administración de servidores.
- Inicio de sesión con correo y contraseña contra la API móvil de Quarkus.
- Inicio de sesión con Google mediante Credential Manager: la app obtiene un
  Google ID token y lo entrega al endpoint móvil de JChat; las credenciales del
  servidor no se incluyen en el APK.
- Configuración de varias direcciones de servidor, selección de una instancia
  guardada y detección de la dirección del backend.
- Tokens de sesión separados por servidor y cifrados con AES-GCM usando una
  clave de Android Keystore.
- Indicador de conectividad. Si el backend deja de responder y hay una sesión
  local, la app conserva la pantalla autenticada en lugar de volver al login.
- Búsqueda exacta de cuentas verificadas por correo en el servidor conectado.
- Inicio de una conversación directa local desde un resultado de búsqueda.
- Tema claro/oscuro y colores dinámicos.

La lista de servidores permite guardar y seleccionar instancias, pero **no
mantiene conexiones simultáneas a todas ellas**.

## Almacenamiento local cifrado

La app usa SQLCipher para `jchat-local.db`. Al primer arranque genera una clave
aleatoria de 256 bits y la protege con AES-GCM bajo Android Keystore. SQLCipher
abre la base con esa clave; la aplicación no sustituye errores de apertura por
una base SQLite sin cifrar. La base incluye estructuras locales para:

- servidores, cuentas y contactos;
- conversaciones directas o grupales y sus participantes;
- mensajes, contenido legible localmente y sobres E2EE;
- estado de entrega y paquetes pendientes para futuros reintentos;
- estado de proveedores de cifrado E2EE.

Los mensajes locales se consultan desde SQLCipher para las pantallas de chats y
conversación. La clave envuelta y los archivos de base de datos se excluyen de
las copias de seguridad de Android: no es posible restaurar esa base en otro
dispositivo sin su clave original. Borrar los datos o desinstalar la app elimina
el acceso a los chats locales.

## Límites actuales

La persistencia cifrada y las interfaces de lectura están preparadas, pero la
sincronización que las llenaría todavía no está conectada al backend ni al
gateway Rust. Por eso una instalación nueva muestra chats vacíos, sin mensajes
inventados. También siguen pendientes:

- sincronización y entrega real de mensajes, ACKs y reintentos automáticos;
- conexiones WebSocket simultáneas a varios servidores;
- alta y administración funcional de grupos;
- llamadas de voz/video;
- integración de Signal u otro proveedor E2EE;
- sincronización del perfil, privacidad y preferencias de notificaciones.

La tabla de paquetes pendientes no envía ni reintenta mensajes por sí sola; el
cliente de Realtime y el flujo de cifrado aún deben conectarse a ese
almacenamiento.

## Requisitos y configuración

- Android Studio con Android SDK 36.1.
- JDK compatible con Android Gradle Plugin 9.0.1.
- Android 8.0 (API 26) o posterior.
- Un backend Quarkus accesible desde el emulador o dispositivo.

La URL del backend se configura con la propiedad Gradle
`jchatBackendUrl`. Su valor predeterminado es `http://10.0.2.2:9016`, que
corresponde a la computadora anfitriona desde el emulador Android. Para un
dispositivo físico, usa un nombre DNS o una IP alcanzable desde la red del
dispositivo, por ejemplo:

```powershell
Set-Location app
.\gradlew.bat :app:assembleDebug "-PjchatBackendUrl=http://<IP-DEL-BACKEND>:9016"
```

No uses la dirección del frontend web en esta propiedad: debe ser la URL del
backend. Para instalaciones de producción utiliza HTTPS y configura el
certificado del servidor. El permiso de red está declarado en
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