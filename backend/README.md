# quarkus-java-native

This project uses Quarkus, the Supersonic Subatomic Java Framework.

If you want to learn more about Quarkus, please visit its website: <https://quarkus.io/>.

## Running the application in dev mode

You can run your application in dev mode that enables live coding using:

```shell script
./gradlew quarkusDev
```

> **_NOTE:_** Quarkus Dev UI is available only in dev mode at
> <http://192.168.1.51:9016/q/dev/>.

The application binds to `0.0.0.0` in dev mode so it can be reached from other
devices on your local network. On the computer running Quarkus, find its LAN
IPv4 address with `hostname -I`, then open `http://<LAN-IP>:9016/` on another
device. For example, if the address is `192.168.1.51`, use
`http://192.168.1.51:9016/`. The JSON endpoint is at
`http://<LAN-IP>:9016/api/health/connections`; locally, use
<http://192.168.1.51:9016/>. If a host firewall is enabled, allow inbound TCP
connections to port `9016` from your trusted local subnet only. Binding to
`0.0.0.0` listens on every network interface; do not forward this dev server's
port to the public internet.

The dashboard checks
PostgreSQL, SMTP, Google OAuth configuration, MinIO, and the configured Python
and video services. Database connection status is reported separately from
table statistics, so an unmigrated schema does not appear as a failed database
connection.

If a web frontend on another device calls the API directly, add that
frontend's exact origin (including scheme and port) to `AUTH_CORS_ORIGINS` and
`AUTH_FRONTEND_ORIGIN`. `https://youtube.jakdev.com`, `https://jchat.jakdev.com`,
`http://192.168.1.43:3000`, `http://192.168.1.51:3000`, and
`http://localhost:3000` are allowed by default. If either environment variable
is set, its value replaces the defaults and must include every origin that
should be allowed. The API supports credentialed CORS requests and preflight
headers; do not use wildcard origins with credentialed cookies.
Password-reset links use the requesting frontend's `Origin` (or `Referer` if
`Origin` is absent) only when that origin is in `AUTH_FRONTEND_ORIGIN`. Other
origins fall back to the first configured frontend origin; configure every
frontend domain that should receive its own password-reset link.

Verification emails use the public origin of the instance that received the
registration. Android sends that origin with its mobile registration request;
it must be included in `AUTH_FRONTEND_ORIGIN`, otherwise registration is
rejected instead of sending a link to a different instance. The email opens
`/verify-email?token=...` on that origin. The web and Android clients require an
explicit confirmation action and then submit the token by `POST`; the existing
`GET /api/auth/verify-email` endpoint remains available for compatibility.
The mobile app uses `POST /api/mobile/auth/register` and
`POST /api/mobile/auth/verify-email`; its verification request is sent directly
to the origin carried by the email link, without changing the app's saved
server selection.

The PostgreSQL schema is managed manually with pgModeler. Quarkus does not run
Flyway migrations or change the schema at startup; Hibernate schema management
is also disabled. Keep the tables and columns expected by the application in
sync with its entities. The database must still be reachable and
`DATABASE_PASSWORD` must be configured.

To provide the database password locally without saving it in this repository,
provide it when prompted in the terminal before starting Quarkus:

```shell
read -rsp "PostgreSQL password: " DATABASE_PASSWORD
echo
export DATABASE_PASSWORD
./gradlew quarkusDev
unset DATABASE_PASSWORD
```

## Realtime administration

Rust admite eventos de señalización de llamadas de voz y video directamente
por WebSocket; Quarkus no retransmite la señalización ni expone credenciales
TURN. Para despertar dispositivos Android desconectados, el flujo FCM de voz
usa las rutas internas descritas abajo. Quarkus reutiliza el JWT Realtime RS256
y sus claims existentes; no se agregan tablas, migraciones, historial ni
credenciales de llamada persistentes.

## Push notifications

FCM is optional. Configure `FIREBASE_CREDENTIALS_PATH` with a protected
Firebase Admin service-account JSON file outside the repository and set
`PUSH_TOKEN_ENCRYPTION_KEY` to a Base64-encoded 32-byte key. If the push key is
unset, development mode can reuse `SMTP_CONFIG_ENCRYPTION_KEY`; production
should use a dedicated key. Never commit the Firebase JSON or either key.
Quarkus stores only AES-GCM ciphertext in `dispositivo_push_endpoints`.

The authenticated Android endpoints are `POST /api/mobile/push/register` and
`DELETE /api/mobile/push/register`. Rust calls
`POST /api/internal/realtime/message-pending` with the shared
`REALTIME_ADMIN_TOKEN` only after queuing a message in RAM. The request contains
identity, device and message identifiers but no payload or plaintext.
For voice calls only, Rust resolves active FCM-registered devices through
`POST /api/internal/realtime/call-targets`, then dispatches
`POST /api/internal/realtime/call-pending` after recording the invite in its
bounded, TTL-limited RAM registry. Call pushes are high priority and their FCM
TTL is capped below the remaining invite lifetime. They contain only the opaque
call ID, `kind=call_invite`, caller/recipient identity and device IDs,
`call_type=VOICE`, and creation/expiry timestamps; they never include signaling,
media, or message content. Video calls do not use this push path. Both internal
routes require the shared admin bearer token, and push targets are rechecked
against the recipient's active device binding.
The existing `dispositivo_push_endpoints` table is reused; this implementation
does not create migrations or modify PostgreSQL.

The effective message persistence policy is exposed to authenticated clients at
`GET /api/realtime/message-policy`. It is server-wide and reads
`REALTIME_MESSAGE_PERSISTENCE_MODE`; supported values are `NONE` and `RAM`.
`POSTGRESQL` is rejected explicitly because it is not implemented. The same
environment value and RAM limits must be configured in Rust. Quarkus does not
persist message envelopes or execute migrations for this feature.

The admin endpoints under `/api/admin/realtime/*` return HTTP 503 when
Quarkus has no `REALTIME_ADMIN_TOKEN`. Set the same random token of at least
32 bytes in both the Quarkus and Rust process environments, then restart both
services. `REALTIME_ADMIN_BASE_URL` is configured in Quarkus and defaults to
`http://127.0.0.1:9020`.

For local Windows development, run `.\realtime\scripts\start-local-stack.ps1`
from the repository root to generate a temporary shared token and start both
services. It requires the matching Rust public/private key pair and the usual
Quarkus environment variables to be configured, and passes both key paths to
Quarkus and Rust. For separate service launches and deployment instructions,
see [`realtime/README.md`](../realtime/README.md). This token is server-to-server
configuration; it does not belong in `web/.env` or NGINX.

Administrators can generate the initial Realtime RSA pair from **Perfil del
servidor**. Both files remain outside the repository in the platform-specific
secure key directory. The operation is one-time: the UI disables further
generation when any key file already exists. After generation, restart Quarkus
and Rust before using Realtime.

After applying `backend/doc/migracion_configuracion_smtp.sql`, configure the
shared configuration encryption key. In development mode, if `SMTP_CONFIG_ENCRYPTION_KEY` is
unset, Quarkus creates and reuses a 32-byte key at
`~/.config/quarkus-java-native/smtp-encryption.key`. Keep this file and back it
up securely because it is required to decrypt SMTP passwords and Google OAuth
client secrets stored in PostgreSQL. For production, configure
`SMTP_CONFIG_ENCRYPTION_KEY` in the backend environment using a Base64-encoded
32-byte key (for example,
`openssl rand -base64 32`); keep it outside the repository and use the same key
for every backend instance. Never replace the key while encrypted credentials
exist. Outside development mode, the backend can start without this key, but
it cannot save or decrypt stored credentials until it is
configured. The administrator can configure the sender, SMTP connection, and
email-verification switch in Dashboard → Configuración, and Google OAuth in
Dashboard → Acceso con Google.
The SMTP password is encrypted with AES-256-GCM and is never returned by the
settings API. Use a provider-specific app password, not an account password.

SMTP configuration and send failures are logged to `logs/quarkus.log`; logs
never include the configured password. The administrator can send a test email
to their account from the settings page. SMTP changes take effect immediately.
Email verification is disabled until enabled in the same page after a
successful SMTP test. The first registered administrator remains exempt.
To watch these messages while testing email delivery, run `tail -f
logs/quarkus.log` from the project directory.

Web and mobile logins use revocable JWT sessions in `auth_sessions`; the web
session token is sent in the HttpOnly `LUNA_SESSION` cookie, while the mobile
app stores its token encrypted with the Android Keystore and sends it as a
Bearer token. No Spring Session table is used. In dev mode, if
`AUTH_JWT_SECRET` is not set, Quarkus creates
a random signing secret at
`~/.config/quarkus-java-native/auth-jwt.secret` with owner-only permissions and
reuses it on subsequent starts. Keep this file to keep existing JWT sessions
valid after restarting the application. JWT sessions created before this
persistent secret exists will need to log in again once.

Outside dev mode, set `AUTH_JWT_SECRET` to the same persistent value on every
application instance; it must contain at least 32 UTF-8 bytes. Changing this
secret invalidates existing JWTs even though their session records remain in
PostgreSQL.
Authentication failures are logged with a safe reason code such as
`token_invalid`, `token_expired`, `session_missing`, `session_revoked`,
`device_revoked`, or `session_device_mismatch`. The log does not include the
JWT, cookie, or user identifiers; protected endpoints keep returning a generic
authentication error.

## Packaging and running the application

The application can be packaged using:

```shell script
./gradlew build
```

It produces the `quarkus-run.jar` file in the `build/quarkus-app/` directory.
Be aware that it’s not an _über-jar_ as the dependencies are copied into the `build/quarkus-app/lib/` directory.

The application is now runnable using `java -jar build/quarkus-app/quarkus-run.jar`.

If you want to build an _über-jar_, execute the following command:

```shell script
./gradlew build -Dquarkus.package.jar.type=uber-jar
```

The application, packaged as an _über-jar_, is now runnable using `java -jar build/*-runner.jar`.

## Creating a native executable

You can create a native executable using:

```shell script
./gradlew build -Dquarkus.native.enabled=true
```

Or, if you don't have GraalVM installed, you can run the native executable build in a container using:

```shell script
./gradlew build -Dquarkus.native.enabled=true -Dquarkus.native.container-build=true
```

You can then execute your native executable with: `./build/quarkus-java-native-1.0.0-SNAPSHOT-runner`

If you want to learn more about building native executables, please consult <https://quarkus.io/guides/gradle-tooling>.

## Related Guides

- REST Jackson ([guide](https://quarkus.io/guides/rest#json-serialisation)): Jackson serialization support for Quarkus REST. This extension is not compatible with the quarkus-resteasy extension, or any of the extensions that depend on it

## Authentication

The authentication API is implemented in Java and uses the existing PostgreSQL
authentication schema from `spring_boot_kotlin`. Password hashes remain BCrypt
compatible. Browser clients receive a revocable JWT in an HttpOnly cookie;
mobile clients receive the same JWT in the response and send it as a Bearer token.

Controllers are separated by client and operation, following the Spring project:

```text
src/main/java/org/benchmark/controller/login/
├── appkotlin/
│   ├── MobileAuthController.java       # Mobile email/password, check, logout
│   └── MobileOAuth2Controller.java     # Google sign-in for mobile
├── nextjs/
│   ├── WebAuthController.java          # Web login, check, logout
│   ├── QrLoginController.java          # Web QR challenge start, poll, exchange
│   ├── GoogleOAuth2Controller.java     # Google OAuth browser flow
│   ├── RegisterController.java         # Register and verify email
│   ├── PasswordResetController.java    # Forgot, validate, and reset password
│   └── SetPasswordController.java      # Set password on an OAuth account
├── AuthRequests.java                   # Shared request DTOs
└── AuthControllerSupport.java          # Shared response and token helpers
```

Services and persistence models remain in `src/main/java/org/benchmark/auth/`.

The migrated endpoints are:

- `POST /api/auth/login`, `GET /api/auth/check`, `POST /api/auth/logout`
- `POST /api/mobile/auth/login`, `GET /api/mobile/auth/check`, `POST /api/mobile/auth/logout`
- `POST /api/auth/qr/{start,status,exchange}` for short-lived web login challenges
- `POST /api/mobile/auth/qr/details` and `/qr/approve` for authenticated QR approval
- `GET /api/mobile/auth/linked-devices` and
  `DELETE /api/mobile/auth/linked-devices/{sessionId}` for mobile session management
- `GET /api/mobile/contacts/search?email=...` searches for a single exact email
  match. It requires an active mobile session and returns only verified,
  enabled, non-blocked accounts other than the requesting user.
- `POST /api/auth/register`, `GET/POST /api/auth/verify-email`,
  `POST /api/auth/resend-verification`, and
  `POST /api/mobile/auth/resend-verification`
- `POST /api/mobile/auth/register` and
  `POST /api/mobile/auth/verify-email` for Android registration and explicit
  verification against the instance URL in the email
- `POST /api/auth/forgot-password`, `GET /api/auth/validate-reset-token`,
  `POST /api/auth/reset-password`, and authenticated `POST /api/auth/set-password`
- Admin-only `GET/PUT /api/admin/smtp` and `POST /api/admin/smtp/test`
- Admin-only `GET /api/admin/federation/alliances`,
  `POST /api/admin/federation/preview`,
  `POST /api/admin/federation/alliances/propose`,
  `POST /api/admin/federation/alliances/{allianceId}/accept`, and
  `POST /api/admin/federation/alliances/{allianceId}/revoke` manage requests
  and signed alliance changes. Remote descriptors are fetched from
  `/api/federation/v1/descriptor` and proposals are sent to
  `/api/federation/v1/alliances/proposals`.
- Admin-only `GET/PUT /api/admin/federation/profile` manages which server
  profile fields appear in the signed public descriptor. Admin-only
  `POST /api/admin/federation/profile/identity` creates the signing identity
  once, verifies the private key, and enables federation without requiring
  endpoint registration.
- Admin-only `POST /api/admin/configuration-backup/export` and
  `POST /api/admin/configuration-backup/import` create and restore encrypted
  configuration backups. The archive covers accounts and their single role,
  SMTP and Google credentials, QR access, the server profile and image, and
  federated server identities, endpoints, keys, and alliances. Password hashes
  and secrets are encrypted inside the archive; SMTP and Google secrets are
  re-encrypted with the destination server's `SMTP_CONFIG_ENCRYPTION_KEY`.
  The optional federation private key is validated against the server's public
  identity before it is staged at `FEDERATION_SIGNING_PRIVATE_KEY_PATH`.
  Import is restricted to a new database containing only the importing
  administrator. The account is matched by normalized email and retains its
  local database ID and administrator role. If another imported account has
  the same username as the new administrator, it receives a `_restored` suffix.
  Verification tokens, active sessions, conversations, and mobile identity or
  device keys are not included; back up application data separately.
- `POST /api/federation/v1/alliances/proposals` verifies the signed descriptor
  and proposal before registering a newly contacted JChat server as known.
  `POST /api/federation/v1/alliances/{allianceId}/acceptance` receives signed
  acceptance from the other server. Revocation-event synchronization and
  message transport are not implemented.
- Google web OAuth at `/api/auth/google/{prepare,redirect,callback}` and mobile
  Google sign-in at `POST /api/mobile/auth/google`

Set the following environment variables before using authentication:

| Variable | Purpose |
| --- | --- |
| `DATABASE_URL`, `DATABASE_USERNAME`, `DATABASE_PASSWORD` | Existing PostgreSQL database and credentials |
| `AUTH_JWT_SECRET` | Random secret of at least 32 UTF-8 bytes used to sign tokens |
| `AUTH_FRONTEND_ORIGIN` | Comma-separated allowlist of frontend origins |
| `AUTH_CORS_ORIGINS` | Comma-separated origins permitted to call the API with credentials |
| `AUTH_COOKIE_SECURE` | Set to `true` behind HTTPS; use `false` only for local development |
| `SMTP_CONFIG_ENCRYPTION_KEY` | Base64-encoded 32-byte key used to encrypt SMTP passwords and Google OAuth client secrets stored in PostgreSQL |
| `AUTH_QR_LOGIN_ENABLED` | Set to `true` after setup is complete to enable QR login; defaults to `false` |
| `FEDERATION_SIGNING_PRIVATE_KEY_PATH` | Path to this server's Ed25519 PKCS#8 private key used to sign descriptors, alliance proposals, acceptances, and revocations |
| `FEDERATION_SERVER_PROFILE_IMAGE_DIRECTORY` | Optional directory for the uploaded server profile image; defaults to `src/main/resources/META-INF/resources/img` relative to the backend working directory |
| `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET` | Optional Google OAuth web credential fallback; configure web credentials in Dashboard → Acceso con Google |

For server descriptors and alliance operations, configure
`FEDERATION_SIGNING_PRIVATE_KEY_PATH` with the PKCS#8 private key matching the
active public key and key ID in `servidor_instancia`. The private key remains
outside PostgreSQL. The server verifies the key pair before signing; federation
descriptors and alliance operations are unavailable when it is missing or does
not match. If unset, the server profile's identity setup stores the generated
key at `${user.home}/.jchat/federation-signing-key.pem`; keep this file private
and include it in a protected backup. One server identity may be reachable at
multiple backend domains and ports; each descriptor uses the direct backend
origin that received the request. When an alliance is initiated from the web
admin, the local backend origin advertised to the peer comes from the public
request origin forwarded by the web application. Configure `NGINX_API_URL` in
the web server with the NGINX origin (for example
`http://127.0.0.1:8080`); the web calls Quarkus through `/bak/api/...`, and
NGINX removes `/bak` before proxying to this backend. Public federation routes
remain under `/api/federation/v1/...` and are proxied by the web application.

On an existing database, apply the schema changes required for the federation
tables and a stable local server UUID before enabling federation. In Dashboard
→ Perfil del servidor, use “Generar firma y habilitar federación” once to create
the Ed25519 identity; no backend address needs to be entered there. The server
UUID and signing key remain stable when the profile name changes; do not delete
the private key. Once enabled, the
public descriptor identifies the instance as JChat and only includes the title,
description, image URL, or total registered account count when that server's
administrator explicitly enables each field.
Administrators can upload PNG, JPEG, GIF, BMP, and TIFF images from the server
profile settings. WebP and AVIF are converted to PNG by the browser before
upload; all accepted images are normalized to `server-profile.png` in
`src/main/resources/META-INF/resources/img` when the backend runs from its
directory. Set `FEDERATION_SERVER_PROFILE_IMAGE_DIRECTORY` to an absolute path
if the service uses a different working directory or should store uploads
elsewhere.
The login page reads `/api/public/server-profile`, an unauthenticated endpoint
that returns only profile fields explicitly enabled for publication. The
published image is served from `/api/public/server-profile/image` and returns
404 unless image publication is enabled. The administrator's image preview
uses the authenticated `/api/admin/federation/profile/image` endpoint.

The `backend/doc/base de datos.sql` script defines the `public."user"`,
`smtp_settings`, `google_oauth_settings`, `qr_login_settings`, `auth_sessions`, and
`qr_login_challenges` tables, including the session device metadata columns.
Apply its schema changes to PostgreSQL before using
QR login; Quarkus does not create or migrate these tables at startup. The role,
provider, user-role, user-provider, and password-reset tables must also exist
in the manually managed PostgreSQL schema.
For an existing database, run `backend/doc/migracion_qr_login.sql` to add the
session metadata columns and QR challenge table without rerunning the complete
schema script.
For an existing database, run `backend/doc/migracion_google_oauth.sql` before
opening Dashboard → Acceso con Google. Existing `GOOGLE_CLIENT_ID` and
`GOOGLE_CLIENT_SECRET` environment variables remain the fallback until a
database configuration is saved. The web OAuth module does not change the
environment-based client ID used by mobile ID-token login.
For an existing database, run `backend/doc/migracion_qr_login_settings.sql`
before opening Dashboard → Acceso con QR. The `AUTH_QR_LOGIN_ENABLED`
environment variable remains the fallback until the QR configuration is saved
from the administration page.
For an existing database, apply
`backend/doc/migracion_registro_dispositivo_web.sql` before using Web Realtime.
It allows the `REGISTER_WEB_DEVICE` challenge operation in
`desafios_operacion_identidad`; without this database constraint update, the
web-device registration endpoint fails with HTTP 500 when it inserts a
challenge.
Set `AUTH_DEV_EXPOSE_TOKENS=true` only in a local development environment to
include verification/reset tokens in responses when email delivery is unavailable.

Do not use wildcard origins with credentialed cookies.

For Google Cloud Console, create an OAuth client with application type **Web
application**. Add the frontend origins to **Authorized JavaScript origins**
(origins only, no path):

- `http://localhost:3000`
- `http://192.168.1.43:3000`
- `http://192.168.1.51:3000`
- `https://youtube.jakdev.com`

Add these frontend callback URLs to **Authorized redirect URIs**:

- `http://localhost:3000/api/auth/google/callback`
- `http://192.168.1.43:3000/api/auth/google/callback`
- `http://192.168.1.51:3000/api/auth/google/callback`
- `https://youtube.jakdev.com/api/auth/google/callback`

The browser returns to the Next.js callback route, which forwards the OAuth
response to Quarkus and sets the session cookie on the frontend's domain. The
backend selects the callback URI from the exact frontend origin that started
the flow. Enter the web OAuth client ID and secret in Dashboard → Acceso con
Google; the secret is encrypted at rest. Include each frontend origin in
`AUTH_FRONTEND_ORIGIN`. If Google rejects an
HTTP LAN address, use `localhost` from the same computer or serve the frontend
over HTTPS. For an OAuth consent screen in Testing mode, add the Google
accounts you will use as test users.

## Application configuration

The Spring `application.yml` settings have been translated to Quarkus
properties in `src/main/resources/application.properties`. The HTTP server listens on port `9016` and accepts request bodies up to `5G`,
matching the Spring multipart upload limit. Quarkus does not use Tomcat's
`max-swallow-size` setting.

Set `DATABASE_PASSWORD`, `SMTP_CONFIG_ENCRYPTION_KEY`, `AUTH_JWT_SECRET`,
`GOOGLE_CLIENT_SECRET`, and `MINIO_SECRET_KEY` in the environment. Other
environment overrides for the migrated infrastructure settings include:

- Database: `DATABASE_URL`, `DATABASE_USERNAME`
- OAuth: `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET`
- MinIO: `MINIO_ENDPOINT`, `MINIO_ACCESS_KEY`, `MINIO_BUCKET`, `MINIO_PUBLIC_URL`
- Local storage: `STORAGE_BASE_PATH`, `STORAGE_MOVIES_PATH`,
  `STORAGE_SERIES_PATH`, `STORAGE_MUSIC_PATH`
- Python/video services: `PYTHON_SERVICE_BASE_URL`,
  `PYTHON_SERVICE_INTERNAL_URL`, `VIDEO_WINDOWS_BASE_URL`,
  `VIDEO_WINDOWS_OUTPUT_DIRECTORY`, `VIDEO_BACKEND_BASE_URL`
- Logging: `APP_LOG_LEVEL`, `AUTH_SQL_LOG`

Spring Session JDBC is not carried over: Quarkus authentication uses signed JWTs
with revocable session records in `auth_sessions`. The existing Spring
configuration contained live database, SMTP, Google OAuth, and MinIO
credentials. They were not copied; rotate those credentials and keep their new
values outside the repository.

## Provided Code

### REST

Easily start your REST Web Services

[Related guide section...](https://quarkus.io/guides/getting-started-reactive#reactive-jax-rs-resources)
