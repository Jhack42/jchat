# JChat Web

Interfaz web de JChat construida con Next.js App Router, TypeScript y Tailwind
CSS.

## Desarrollo

Configura la URL del backend en `web/.env`:

```env
BACKEND_API_URL=http://192.168.1.43:9016
```

La variable se usa desde el servidor Next.js y no se expone al navegador.
Para federación, configura `BACKEND_API_URL` con una dirección directa del
backend a la que también puedan conectarse los servidores pares; no uses aquí
el dominio del frontend. La web administra el backend, pero las conexiones de
federación se realizan directamente entre backends.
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

La aplicación estará disponible en `http://localhost:3000` (o en el puerto
3000 de la IP `192.168.1.43` de esta computadora). Next.js permite ese host
para los recursos y WebSocket de HMR en desarrollo. Limita el servidor a una
red de confianza; no lo expongas a Internet.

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
de Route Handlers protegidos y actualiza cada cinco segundos. Quarkus consulta
el gateway Rust con `REALTIME_ADMIN_TOKEN`; véase
[`../realtime/README.md`](../realtime/README.md) para configurarlo. La tabla
solo muestra metadatos que Rust obtiene del JWT validado y del ciclo de vida
del socket; no incluye direcciones IP.
`src/app/api/auth/resend-verification/route.ts` implementa el reenvío del
correo mediante `POST /api/auth/resend-verification` del backend.
Las rutas `src/app/api/auth/qr/*` actúan como proxy del flujo QR y no exponen
el secreto de consulta del navegador al JavaScript del cliente.
