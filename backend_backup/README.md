# quarkus-java-native

This project uses Quarkus, the Supersonic Subatomic Java Framework.

If you want to learn more about Quarkus, please visit its website: <https://quarkus.io/>.

## Running the application in dev mode

You can run your application in dev mode that enables live coding using:

```shell script
./gradlew quarkusDev
```

> **_NOTE:_** Quarkus Dev UI is available only in dev mode at
> <http://localhost:9011/q/dev/>.

The application binds to `0.0.0.0` in dev mode so it can be reached from other
devices on your local network. On the computer running Quarkus, find its LAN
IPv4 address with `hostname -I`, then open `http://<LAN-IP>:9011/` on another
device. For example, if the address is `192.168.1.49`, use
`http://192.168.1.49:9011/`. The JSON endpoint is at
`http://<LAN-IP>:9011/api/health/connections`; locally, use
<http://localhost:9011/>. If a host firewall is enabled, allow inbound TCP
connections to port `9011` from your trusted local subnet only. Binding to
`0.0.0.0` listens on every network interface; do not forward this dev server's
port to the public internet.

The dashboard checks
PostgreSQL, SMTP, Google OAuth configuration, MinIO, and the configured Python
and video services. Database connection status is reported separately from
table statistics, so an unmigrated schema does not appear as a failed database
connection.

If a web frontend on another device calls the API directly, add that
frontend's exact origin (including scheme and port) to `AUTH_CORS_ORIGINS` and
`AUTH_FRONTEND_ORIGIN`. `https://youtube.jakdev.com` and the local Next.js
origin are allowed by default. The API supports credentialed CORS requests and
preflight headers; do not use wildcard origins with credentialed cookies.
Password-reset links use the requesting frontend's `Origin` (or `Referer` if
`Origin` is absent) only when that origin is in `AUTH_FRONTEND_ORIGIN`. Other
origins fall back to the first configured frontend origin; configure every
frontend domain that should receive its own password-reset link.

The PostgreSQL schema is managed manually with pgModeler. Quarkus does not run
Flyway migrations or change the schema at startup; Hibernate schema management
is also disabled. Keep the tables and columns expected by the application in
sync with its entities. The database must still be reachable and
`DATABASE_PASSWORD` must be configured.

To provide the database password locally without saving it in this repository,
provide it when prompted in the terminal before starting Quarkus. The same
command also prompts for the Gmail App Password:

```shell
read -rsp "PostgreSQL password: " DATABASE_PASSWORD
echo
export DATABASE_PASSWORD
read -rsp "Gmail app password: " MAIL_PASSWORD
echo
export MAIL_PASSWORD
./gradlew quarkusDev
unset MAIL_PASSWORD
unset DATABASE_PASSWORD
```

Email delivery uses Gmail SMTP with authentication required and STARTTLS
required on port `587`; authentication is restricted to `PLAIN` and `LOGIN`
with the Gmail App Password (not XOAUTH2). The sender and SMTP username default to
`cacereshilasacajhack@gmail.com`, and can be overridden with `MAIL_FROM` and
`MAIL_USERNAME`. Never put the app password in `application.properties` or
commit it.

SMTP configuration and send failures are logged to `logs/quarkus.log`. The
logs include the SMTP host, port, authentication mode, and exception causes,
and the application diagnostic entries never include the password or email
token. The Quarkus test mailer is mocked and may print test message bodies.
If Gmail reports `BadCredentials`,
replace `MAIL_PASSWORD` with a current Google App Password and verify that
`MAIL_USERNAME` matches the account that generated it.
To watch these messages while testing email delivery, run `tail -f
logs/quarkus.log` from the project directory.

The Next.js web login persists sessions in the existing Spring-compatible
`spring_session` table and sends the `LUNA_SESSION` cookie. It does not keep
those sessions in process memory, and it does not create or migrate the Spring
session tables. The existing `spring_session_attributes` table is left
untouched; Quarkus resolves web sessions from `principal_name` in
`spring_session`. Mobile and Google JWT sessions continue to use
`auth_sessions`, which must already exist in the manually managed schema. In
dev mode, if `AUTH_JWT_SECRET` is not set, Quarkus creates
a random signing secret at
`~/.config/quarkus-java-native/auth-jwt.secret` with owner-only permissions and
reuses it on subsequent starts. Keep this file to keep existing JWT sessions
valid after restarting the application. JWT sessions created before this
persistent secret exists will need to log in again once.

Outside dev mode, set `AUTH_JWT_SECRET` to the same persistent value on every
application instance; it must contain at least 32 UTF-8 bytes. Changing this
secret invalidates existing JWTs even though their session records remain in
PostgreSQL.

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
- `POST /api/auth/register`, `GET /api/auth/verify-email`,
  `POST /api/auth/resend-verification`, and
  `POST /api/mobile/auth/resend-verification`
- `POST /api/auth/forgot-password`, `GET /api/auth/validate-reset-token`,
  `POST /api/auth/reset-password`, and authenticated `POST /api/auth/set-password`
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
| `MAIL_HOST`, `MAIL_PORT`, `MAIL_USERNAME`, `MAIL_PASSWORD`, `MAIL_FROM` | SMTP settings |
| `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET`, `GOOGLE_REDIRECT_URI` | Google OAuth client configuration |

The `auth_sessions` table and the existing user, role, provider, user-role,
user-provider, and password-reset tables must already exist in the manually
managed PostgreSQL schema. Quarkus does not create them.
Set `AUTH_DEV_EXPOSE_TOKENS=true` only in a local development environment to
include verification/reset tokens in responses when email delivery is unavailable.

Do not use wildcard origins with credentialed cookies.

## Application configuration

The Spring `application.yml` settings have been translated to Quarkus
properties in `src/main/resources/application.properties`. The HTTP server listens on port `9011` and accepts request bodies up to `5G`,
matching the Spring multipart upload limit. Quarkus does not use Tomcat's
`max-swallow-size` setting.

Set `DATABASE_PASSWORD`, `MAIL_PASSWORD`, `AUTH_JWT_SECRET`,
`GOOGLE_CLIENT_SECRET`, and `MINIO_SECRET_KEY` in the environment. Other
environment overrides for the migrated infrastructure settings include:

- Database: `DATABASE_URL`, `DATABASE_USERNAME`
- Mail: `MAIL_HOST`, `MAIL_PORT`, `MAIL_USERNAME`, `MAIL_FROM`
- OAuth: `GOOGLE_CLIENT_ID`, `GOOGLE_REDIRECT_URI`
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
