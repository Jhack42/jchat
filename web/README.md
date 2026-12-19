# JChat Web

Interfaz web de JChat construida con Next.js App Router, TypeScript y Tailwind
CSS.

## Desarrollo

Configura en `web/.env` el origen de NGINX:

```env
NGINX_API_URL=http://127.0.0.1:8080
```

La variable solo se usa en el servidor Next.js y no se expone al navegador.
Next.js envía las peticiones de backend a `/bak/api/...` en NGINX; NGINX quita
`/bak` y las reenvía a Quarkus en `9016`. El valor de la variable es el origen,
sin `/bak` ni `/api`. Las rutas de la web como `/api/admin/realtime/*` siguen
siendo Route Handlers de Next.js. Para Rust, NGINX conserva `/ws` para el
WebSocket y quita ese prefijo de `/ws/{ruta Rust}` antes de reenviar a
`9020`; la web nunca se conecta directamente a Quarkus ni a Rust.
El Route Handler `/api/auth/login` reenvía las credenciales a
`/api/auth/login` del backend y conserva la cookie HttpOnly de sesión.
El registro se envía desde `/register` a `/api/auth/register`; la asignación del
rol inicial se decide en Quarkus. Los mensajes de autenticación usan Sileo.
La respuesta del registro incluye `message`, `notificationTitle`, `accountStatus`,
`emailSent` y `emailStatus` (`sent`, `failed` o `unknown`); la notificación
muestra el título y el mensaje devueltos por el backend. `unknown` significa
que SMTP no confirmó la aceptación y el correo podría haberse entregado.
Desde el diálogo de verificación se puede solicitar que el correo se envíe
varias veces. Cada reenvío genera un token nuevo, por lo que solo el enlace
más reciente seguirá vigente.
Los iconos de la interfaz se implementan con `lucide-react`. El indicador del
login consulta `/api/auth/check` mediante `/api/status` cada 30 segundos y
muestra el estado de conexión sin requerir una sesión. El inicio de sesión
muestra primero un QR temporal; el acceso por correo y contraseña sigue
disponible como alternativa. El QR se aprueba únicamente desde una sesión
autenticada de la app móvil de JChat y se intercambia por una cookie HttpOnly
de un solo uso. La cookie temporal de consulta permanece HttpOnly y dura dos
minutos.

Ejecuta el servidor de desarrollo desde esta carpeta:

```bash
pnpm dev
```

Next.js escucha en `http://localhost:3016/web` y se ejecuta por separado de NGINX.
Abre la aplicación desde el origen donde Next.js esté publicado. NGINX escucha
en `http://localhost:8080` para servir el panel de diagnóstico y recibir las
llamadas backend del servidor Next.js; no actúa como proxy del frontend.
En desarrollo, las IP `192.168.1.43` y `192.168.1.51` están permitidas en
`next.config.ts` para que Next.js acepte los recursos y el WebSocket HMR desde
la LAN. Si cambia la IP usada para abrir el servidor de desarrollo, agrégala a
`allowedDevOrigins` y reinicia `pnpm dev`.

## Rutas

El App Router convierte cada carpeta que contiene `page.tsx` en una ruta:

- `src/app/page.tsx` → `/`
- `src/app/login/page.tsx` → `/login`
- `src/app/register/page.tsx` → `/register`
- `src/app/dashboard/messages/page.tsx` → `/dashboard/messages`
- `src/app/dashboard/contacts/page.tsx` → `/dashboard/contacts`
- `src/app/dashboard/files/page.tsx` → `/dashboard/files`
- `src/app/dashboard/settings/page.tsx` → `/dashboard/settings`
- `src/app/admin/settings/backup/page.tsx` → `/admin/settings/backup`
- `src/app/admin/realtime/page.tsx` → `/admin/realtime` (solo administradores)

Los archivos `route.ts` definen endpoints HTTP, no páginas. Por ejemplo,
`src/app/api/auth/login/route.ts` implementa `/api/auth/login` y
`src/app/api/auth/register/route.ts` implementa `/api/auth/register`.
La página `/` es el inicio privado de JChat: valida la sesión con el backend y
redirige a `/login` cuando no existe o ya no es válida. Tras iniciar sesión se
abre `/`. El shell compartido de `src/components/layout` reúne la barra
superior, navegación lateral y contenido; cada módulo vive en su propia ruta
bajo `/dashboard` y hereda la misma protección de sesión.
La sección `/admin/realtime` requiere `ROLE_ADMIN`, consulta Quarkus a través
de Route Handlers protegidos y actualiza cada cinco segundos. El flujo es
navegador → Next.js → Route Handler → NGINX `/bak/api/...` → Quarkus → Rust.
Quarkus consulta el gateway Rust con `REALTIME_ADMIN_TOKEN`; véase
[`../realtime/README.md`](../realtime/README.md) para configurarlo. La tabla
solo muestra metadatos que Rust obtiene del JWT validado y del ciclo de vida
del socket; no incluye direcciones IP. La cabecera muestra indicadores
independientes: Backend comprueba `/api/status` a través de NGINX y Rust
comprueba el status administrativo completo de Quarkus hacia el gateway.
`src/app/api/auth/resend-verification/route.ts` implementa el reenvío del
correo mediante `POST /api/auth/resend-verification` del backend.
Las rutas `src/app/api/auth/qr/*` actúan como proxy del flujo QR y no exponen
el secreto de consulta del navegador al JavaScript del cliente.
