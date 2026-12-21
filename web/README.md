# JChat Web

Interfaz web de JChat construida con Next.js App Router, TypeScript y Tailwind
CSS.

## Arquitectura y separación

Android, la web y el backend son clientes y procesos independientes. Android no
carga ni llama a Next.js. Next.js tampoco es el backend de la app: los datos de
cuentas, identidades y chats se consultan en Quarkus; los eventos en tiempo real
se transportan mediante Realtime (Rust). Ningún cliente debe depender del otro
cliente para acceder a estos servicios.

NGINX es el punto de entrada compartido y mantiene estas rutas:

- `/` envía la web y sus rutas al proceso Next.js en `127.0.0.1:3016`.
- `/bak/` envía al backend Quarkus en `127.0.0.1:9016`, quitando únicamente el
  prefijo `/bak/`.
- `/nginx/` abre el panel de diagnóstico.
- `/ws` envía la conexión WebSocket a Realtime (Rust) en `127.0.0.1:9020`.

NGINX no define una ruta independiente `/api`. Las solicitudes del navegador a
`/api/...` llegan a Next.js, que puede atenderlas con Route Handlers; esos
handlers pueden llamar al backend usando `/bak/`. Los clientes web que deban
comunicarse directamente con Quarkus usan `/bak/api/...` desde el navegador.
Por ejemplo, el registro del dispositivo Web llama
`/bak/api/identities/devices/web/register/request`; NGINX quita `/bak/` y
Quarkus recibe `/api/identities/devices/web/register/request`.

Android usa el mismo prefijo `/bak/` para llamar directamente al backend y
`/ws` para Realtime. No pasa por Next.js. La web y Android pueden intercambiar
información solo a través de Quarkus o Realtime. Si Next.js se cae, Android
puede seguir usando esos servicios mientras NGINX, Quarkus y Realtime estén
disponibles; una caída de esos servicios compartidos sí afecta a ambos.

El navegador usa `/ws` a través de NGINX para Realtime; no se conecta al puerto
Rust directamente. `WebRealtimeClient` consulta identidad, dispositivos y
tokens en Quarkus directamente por `/bak/api/...`; no pasa esas solicitudes por
los Route Handlers de Next.js.

## Configuración

Configura `web/.env` con el origen de NGINX al que puede acceder el proceso
Next.js:

```env
NGINX_API_URL=http://127.0.0.1:8080
```

La variable se usa solo en el servidor Next.js, no se expone al navegador y
debe ser el origen sin ruta adicional: no agregues `/bak` ni una ruta del
backend. Los Route Handlers construyen las solicitudes hacia Quarkus con el
prefijo `/bak/`; las llamadas directas del navegador usan `/bak/api/...` y no
dependen de esta variable. Si Next.js y NGINX están en máquinas distintas,
reemplaza `127.0.0.1` por la dirección alcanzable de NGINX.

Para Android App Links, configura
`ANDROID_APP_LINK_SHA256_CERT_FINGERPRINTS` con una o más huellas SHA-256
separadas por comas. Next.js publica esas asociaciones en
`/.well-known/assetlinks.json` para el paquete `com.example.jchat`. La huella
debe corresponder al certificado que firma la versión instalada de la app; el
endpoint devuelve un error explícito si falta o tiene un formato inválido.
`jchat.jakdev.com` y `youtube.jakdev.com` ya están declarados en la app; para
otro host, compílala con `-PjchatAppLinkHost=dominio.example`. Cada dominio debe
publicar este archivo y también estar incluido en el APK. Los hosts no incluidos
en el APK usan la página web de verificación.

La verificación del correo usa `GET /verify-email?token=...` para mostrar la
página de confirmación, pero no consume el token hasta que la persona pulsa el
botón. Ese botón envía `POST /api/auth/verify-email`; Android hace el mismo
POST a `/api/mobile/auth/verify-email` en el origen del servidor indicado por
el enlace.

Para desarrollo local:

```bash
pnpm install
pnpm dev
```

Next.js escucha en `http://localhost:3016/`. NGINX escucha en
`http://localhost:8080/` y publica la web, el backend, el panel y Realtime en
sus prefijos correspondientes. `pnpm dev` es para desarrollo: activa HMR y no
debe usarse como servidor público de producción. Para producción ejecuta:

```bash
pnpm build
pnpm start
```

En desarrollo, `jchat.jakdev.com` y las IP `192.168.1.43` y `192.168.1.51`
están permitidas en `next.config.ts` para recursos y HMR desde la LAN. Si
cambia la IP usada para abrir el servidor de desarrollo, actualiza
`allowedDevOrigins` y reinicia `pnpm dev`. Los mensajes del navegador sobre
`/_next/hmr` indican que está conectado al servidor de desarrollo, no al modo
de producción.

## Páginas implementadas

El App Router convierte cada carpeta que contiene `page.tsx` en una página:

- `src/app/page.tsx` → `/` (inicio privado; requiere sesión).
- `src/app/login/page.tsx` → `/login`.
- `src/app/register/page.tsx` → `/register`.
- `src/app/email-redirect/page.tsx` → `/email-redirect`.
- `src/app/verify-email/page.tsx` → `/verify-email` (confirmación explícita de
  correo; abrir la página no consume el token).
- `src/app/dashboard/page.tsx` → `/dashboard` (redirige a `/`).
- `src/app/admin/page.tsx` → `/admin`.
- `src/app/admin/user/page.tsx` → `/admin/user`.
- `src/app/admin/confederados/page.tsx` → `/admin/confederados`.
- `src/app/admin/realtime/page.tsx` → `/admin/realtime`.
- `src/app/admin/settings/backup/page.tsx` → `/admin/settings/backup`.
- `src/app/admin/settings/google/page.tsx` → `/admin/settings/google`.
- `src/app/admin/settings/qr/page.tsx` → `/admin/settings/qr`.
- `src/app/admin/settings/server-profile/page.tsx` →
  `/admin/settings/server-profile`.
- `src/app/admin/settings/smtp/page.tsx` → `/admin/settings/smtp`.

En el código actual no hay páginas para `/dashboard/contacts`,
`/dashboard/files`, `/dashboard/messages` ni `/dashboard/settings`. Si el
navegador solicita esas rutas, Next.js responde 404. Los enlaces actuales de
`ChatHome` a contactos y archivos apuntan a destinos que todavía no existen;
Next.js puede solicitar esas rutas al precargarlas. No son páginas disponibles
hasta que se implementen.

## Route Handlers y comunicación con el backend

Los archivos `src/app/api/**/route.ts` son endpoints HTTP de Next.js, no páginas
ni rutas directas de NGINX a Quarkus. Algunos flujos, como el login, usan esos
handlers para reenviar la solicitud al backend mediante NGINX y conservar la
cookie HttpOnly. El flujo de registro del dispositivo Web llama directamente
desde el navegador a `/bak/api/identities/devices/web/register/request`.

El registro web parte de `/register`; Quarkus decide el rol inicial. La
respuesta incluye `message`, `notificationTitle`, `accountStatus`, `emailSent`
y `emailStatus` (`sent`, `failed` o `unknown`). `unknown` significa que SMTP no
confirmó la aceptación y el correo podría haberse entregado. Desde el diálogo
de verificación se puede solicitar un reenvío; cada reenvío genera un token
nuevo y solo el enlace más reciente sigue vigente.

El login muestra primero un QR temporal; el acceso por correo y contraseña
permanece disponible como alternativa. La app móvil aprueba el QR. Next.js
intercambia el resultado por una cookie HttpOnly de un solo uso, y la cookie
temporal de consulta permanece HttpOnly durante dos minutos.

La sección `/admin/realtime` requiere `ROLE_ADMIN`, consulta Quarkus por medio
de Route Handlers protegidos y actualiza cada cinco segundos. Quarkus consulta
el gateway Rust con `REALTIME_ADMIN_TOKEN`; véase
[`../realtime/README.md`](../realtime/README.md) para configurarlo. La tabla
muestra metadatos obtenidos del JWT validado y del ciclo de vida del socket;
no muestra direcciones IP.

## Diagnóstico de los errores del navegador

- `404` en `/dashboard/contacts` o `/dashboard/files`: esas páginas no existen
  en el código actual. Es un problema de rutas de la web, no de NGINX ni de
  Quarkus.
- `502` en `/api/status` o en un Route Handler: Next.js no pudo completar la
  llamada al backend. Comprueba que `NGINX_API_URL` sea alcanzable desde el
  proceso Next.js, que NGINX esté activo y que Quarkus responda mediante
  `/bak/`.
- `401` al consultar `/api/auth/qr/status`: el desafío QR ya no es válido o
  expiró; inicia un flujo con un QR nuevo.
- `500` o `409` en
  `/bak/api/identities/devices/web/register/request`: la respuesta viene del
  backend. El código HTTP por sí solo no revela la causa; revisa el cuerpo
  JSON de la respuesta y los logs de Quarkus.
- El aviso de Next.js sobre `Date.now()` durante prerenderizado es un problema
  de renderizado de Next.js, no una regla de NGINX. Verifica primero con
  `pnpm build` y `pnpm start`; los mensajes de HMR solo corresponden a
  `pnpm dev`.

Los iconos de la interfaz se implementan con `lucide-react`; los mensajes de
autenticación usan Sileo.

## Persistencia y transferencia inicial de historial

IndexedDB conserva conversaciones y mensajes Web en el navegador. El contenido
de mensajes y bloques de snapshot se cifra con AES-GCM y una `CryptoKey` no
exportable guardada en el almacén `device-keys`; esto protege una copia directa
de los registros de IndexedDB, pero la clave no está ligada a hardware ni a un
desbloqueo separado. Código ejecutado en el mismo origen, incluido un XSS,
puede solicitar el descifrado. No es E2EE ni debe considerarse protección fuerte
del historial frente a una aplicación Web comprometida.

El receptor Web puede validar firmas Ed25519 usando la clave del dispositivo
autorizado consultada a Quarkus, verificar hashes SHA-256, almacenar bloques
cifrados temporalmente y publicar el snapshot solo al finalizar su validación.
El estado incompleto se elimina cuando Web vuelve a abrir/reanudar la
transferencia después de su plazo local de quince minutos. Esta implementación
aún no completa el flujo: Android no atiende las
solicitudes Web ni envía/recupera bloques, por lo que un dispositivo Web todavía
no puede importar el historial mediante la interfaz. No se debe declarar la
sincronización Android → Web ni la recuperación E2E completadas.
