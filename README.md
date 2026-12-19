# JChat

JChat es un proyecto de mensajería con clientes web y Android, un backend de
identidad y administración, y un gateway WebSocket separado para el transporte
de paquetes cifrados. La federación permite que instancias JChat publiquen una
identidad de servidor verificable y administren alianzas entre servidores.

El repositorio contiene cuatro módulos independientes; no existe un comando
único que los compile o ejecute todos:

| Módulo | Tecnología | Función |
| --- | --- | --- |
| [`web/`](web/README.md) | Next.js, React, TypeScript | Cliente web, autenticación, panel y administración |
| [`app/`](app/README.md) | Android, Kotlin, Jetpack Compose | Cliente móvil, sesiones por servidor y almacenamiento local cifrado |
| [`backend/`](backend/README.md) | Java 21, Quarkus, PostgreSQL | API de cuentas, sesiones, administración, identidad y federación |
| [`realtime/`](realtime/README.md) | Rust, Axum, Tokio | Gateway WebSocket para retransmitir paquetes opacos |

## Arquitectura

```text
Navegador ── HTTPS ── Next.js ── API/REST ── Quarkus ── PostgreSQL
Android  ── HTTPS ────────────────────────────┘
   │                                               │
   └── futuro WebSocket con JWT de Realtime ── Rust gateway
                                                 (puerto 9020)

Quarkus también se integra con servicios externos de correo, almacenamiento
MinIO y servicios Python/video cuando están configurados.
```

Quarkus administra las cuentas y emite sesiones JWT. El cliente web mantiene
la sesión en una cookie HttpOnly; Android protege sus tokens con Android
Keystore. El gateway valida JWT de Realtime firmados por Quarkus y retransmite
el contenido cifrado sin descifrarlo. La base PostgreSQL es administrada
manualmente: Quarkus no aplica migraciones ni crea el esquema al arrancar.

## Estado funcional

- **Web:** incluye flujos de inicio de sesión, registro, Google y QR, junto con
  paneles de usuario y administración para correo, acceso Google/QR, copias de
  configuración, perfil del servidor y alianzas de federación.
- **Backend:** implementa cuentas, sesiones revocables, verificación y
  recuperación por correo, OAuth, dispositivos/identidad, configuración
  administrativa y operaciones firmadas de federación.
- **Android:** permite configurar y cambiar entre varios servidores guardados,
  iniciar sesión con correo o Google y conservar la sesión local si el backend
  no responde. SQLCipher protege la base local y la clave de la base se protege
  con Android Keystore. La pantalla de conversación aún no envía mensajes al
  gateway; las preferencias de cifrado y notificación son locales.
- **Realtime:** autentica conexiones y enruta paquetes solo entre dispositivos
  conectados al mismo proceso. Las conexiones, presencia y ACK pendientes son
  temporales y en memoria.

**La mensajería completa aún está en desarrollo.** La app Android lee
conversaciones locales, pero todavía no sincroniza chats reales ni se conecta
al gateway. La integración de identidad/dispositivo, envío y recepción WebSocket,
ACK y reconexión siguen pendientes. MLS en Android es una prueba aislada, no un
proveedor E2EE de producción. El gateway no guarda mensajes: si el destinatario
está desconectado no hay entrega posterior desde el servidor. Consulta los
README de cada módulo para límites y configuración concretos.

## Requisitos

- Java 21 para Quarkus.
- PostgreSQL y el esquema SQL documentado en
  [`backend/doc/base de datos.sql`](<backend/doc/base de datos.sql>).
- Node.js y pnpm 10 para la web.
- Android Studio/Android SDK 36.1 y JDK compatible para Android.
- Rust estable para el gateway.

## Ejecución local

Los cuatro servicios se configuran y arrancan por separado. Usa direcciones
alcanzables desde cada cliente; `localhost` dentro de un emulador Android no es
la computadora anfitriona.

### 1. Backend

Aplica primero el esquema y las migraciones SQL que correspondan a la versión
de la base de datos. Desde PowerShell:

```powershell
Set-Location backend
$env:DATABASE_URL = "jdbc:postgresql://localhost:5432/jchat"
$env:DATABASE_USERNAME = "usuario_local"
$env:DATABASE_PASSWORD = Read-Host "Contrasena de PostgreSQL"
$env:AUTH_COOKIE_SECURE = "false"
$env:AUTH_CORS_ORIGINS = "http://localhost:8080,http://localhost:3016"
$env:AUTH_FRONTEND_ORIGIN = "http://localhost:8080"
.\gradlew.bat quarkusDev
```

La API escucha en `http://localhost:9016`. El modo de desarrollo no debe
exponerse a Internet. Para Google, correo, QR, federación y Realtime hay que
configurar además las credenciales, claves y migraciones indicadas en
[`backend/README.md`](backend/README.md).

### 2. Web

Desde `web/`, configura `NGINX_API_URL` en `.env` con el origen de NGINX:

```env
NGINX_API_URL=http://127.0.0.1:8080
```

Instala dependencias y ejecuta:

```powershell
Set-Location web
pnpm install
pnpm dev
```

Next.js escucha por separado en `http://localhost:3016/web`; NGINX expone la web
mediante `http://localhost:8080/web/`.
NGINX en `http://localhost:8080/nginx/` muestra el panel de diagnóstico y recibe las
llamadas backend desde Next.js en `/bak/api/...`; elimina `/bak` y conserva las
rutas actuales de Quarkus. También mantiene `/api/...` para los clientes
existentes. El endpoint WebSocket Rust permanece en `/ws`, y las rutas HTTP de
Rust usan `/ws/{ruta}`. Agrega el origen exacto de la web a
`AUTH_CORS_ORIGINS` y `AUTH_FRONTEND_ORIGIN` en Quarkus. No uses `*` con
cookies de sesión.

Desde `nginx/`, inicia NGINX después de Quarkus y Rust:

```powershell
Set-Location nginx
.\scripts\start.ps1
```

### 3. Android

Desde `app/`, compila y ejecuta las pruebas unitarias:

```powershell
Set-Location app
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
```

El APK de depuración queda en
`app/app/build/outputs/apk/debug/app-debug.apk`. El valor predeterminado de
`jchatBackendUrl` apunta al backend del emulador Android. Para usar otro host,
compila con `-PjchatBackendUrl=http://<IP-ALCANZABLE>:9016`. Consulta
[`app/README.md`](app/README.md) para almacenamiento, inicio de sesión y límites actuales.

### 4. Gateway Realtime

Desde `realtime/`, genera el par de claves una vez por entorno y ejecuta el
gateway:

```powershell
Set-Location realtime
cargo run -- keys generate
cargo run --release -- run
```

El generador guarda la pública en `realtime/keys/realtime-public.pem` y la
privada fuera del proyecto, en `%LOCALAPPDATA%\JChat\Realtime\keys`. Configura
las rutas que imprime como variables de entorno de Quarkus. Realtime valida
tokens con la pública; no necesita ni incluye la privada. No se requieren
archivos `.env`. Consulta [la guía de Realtime](realtime/README.md) para
rotación y despliegue.

## Pruebas

Ejecuta cada suite desde su módulo:

```powershell
# Android
cd app
.\gradlew.bat :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin

# Backend
cd ..\backend
.\gradlew.bat test

# Web
cd ..\web
pnpm lint
pnpm build

# Realtime
cd ..\realtime
cargo fmt --check
cargo test
```

La prueba Android de SQLCipher es instrumental y requiere un emulador o
dispositivo; compilarla no sustituye ejecutarla en Android.

## Configuración y seguridad

- No guardes contraseñas, tokens OAuth, claves JWT/Ed25519/RSA ni archivos
  `.env` en Git. Rota cualquier secreto que haya sido expuesto.
- Mantén `DATABASE_PASSWORD`, `AUTH_JWT_SECRET` y
  `SMTP_CONFIG_ENCRYPTION_KEY` fuera del repositorio. La clave de cifrado SMTP
  debe conservarse mientras existan secretos cifrados en PostgreSQL.
- Aplica manualmente los scripts de esquema/migración antes de activar las
  funciones correspondientes. No asumas que Quarkus actualiza PostgreSQL al
  arrancar.
- Para producción usa HTTPS/WSS, restringe CORS a orígenes conocidos, limita
  acceso de red al backend/gateway y redacta tokens del subprotocolo WebSocket
  en los logs del proxy.
- La base SQLCipher Android y su clave envuelta se excluyen de la copia de
  seguridad del sistema. Desinstalar o borrar los datos de la app elimina la
  clave local y, por tanto, el acceso a esa base.

## Documentación adicional

- [Backend: configuración, API y migraciones](backend/README.md)
- [Web: rutas y autenticación](web/README.md)
- [Android: almacenamiento local y compilación](app/README.md)
- [Realtime: protocolo y despliegue](realtime/README.md)
- [Contrato de identidad y Realtime](backend/doc/contrato-identidad-realtime.md)
- [Protocolo de identidad portable y descubrimiento](backend/doc/protocolo-identidad-portable-y-descubrimiento.md)