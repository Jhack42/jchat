# POC MLS-RS para Android

Evaluacion aislada de MLS-RS 0.58.1 con RustCrypto, UniFFI, Kotlin, Room y
SQLCipher. Esta POC no es una integracion de produccion y no cambia los
contratos de Quarkus, el JWT RS256 ni el protocolo WebSocket de JChat.

## Resultados

- Compilaron las bibliotecas nativas para `arm64-v8a`, `armeabi-v7a`,
  `x86_64` y `x86` con NDK API 26.
- Los dos tests nativos pasaron: intercambio MLS, rechazo de un cliente no
  miembro, incorporacion y eliminacion de un miembro, y recuperacion del
  estado al recrear clientes.
- Los dos tests instrumentados pasaron en un emulador Pixel 6 con Android
  API 37. Verifican rechazo/aceptacion local de solicitudes, KeyPackage,
  cifrado y descifrado, cliente no autorizado, alta/baja de miembro, SQLCipher
  y recuperacion despues de cerrar y volver a abrir Room.
- Los cinco tests de Rust Realtime pasaron. Un test acotado confirma que
  `encrypted_payload` se serializa sin alterarse; no es una prueba de extremo
  a extremo del WebSocket.

El emulador disponible fue API 37; no habia imagen API 26 instalada. Por eso,
`minSdk = 26` y el enlace NDK con API 26 se verificaron, pero el funcionamiento
en tiempo de ejecucion sobre Android 8.0/API 26 no se ha demostrado.
Los clientes A, B y C son instancias logicas con bases Room separadas en el
mismo emulador, no dispositivos fisicos distintos ni procesos/instalaciones
independientes.

## Alcance no verificado

- La entrega del KeyPackage se simula en memoria. No hay endpoint MLS/KeyPackage
  en Quarkus y no se anadieron endpoints, migraciones ni contratos.
- El test de contacto es una compuerta local de aceptacion/rechazo; no prueba
  autorizacion persistente entre usuarios en el backend.
- La prueba de Realtime valida la serializacion de un evento; no ejecuta una
  conversacion MLS completa a traves del WebSocket real.
- La recuperacion probada cierra y vuelve a abrir Room en el mismo proceso. No
  cubre muerte del proceso, reinicio del dispositivo, restauracion desde backup
  ni concurrencia entre dispositivos.

Por tanto, el nucleo MLS-RS/UniFFI/Room/SQLCipher supera las pruebas ejecutadas,
pero la POC arquitectonica completa sigue incompleta. No se recomienda aprobar
MLS-RS para produccion basandose solo en estos resultados.

## Seguridad y mantenimiento

- El cifrado MLS, la generacion de claves de firma y el estado del grupo se
  ejecutan en Rust nativo mediante UniFFI; Kotlin invoca la fachada y conecta
  Room/SQLCipher y Android Keystore.
- El backend no recibio claves privadas ni estado MLS durante esta POC. El
  modelo existente `IdentityDevice` guarda claves publicas de firma/cifrado;
  la distribucion de KeyPackages sigue pendiente.
- El WebSocket mantiene `encrypted_payload` como texto opaco y lo copia al
  evento de entrega. No se modifico el transporte ni el JWT.
- SQLCipher cifra la base local y una clave AES-GCM de Android Keystore protege
  la clave de la base. La prueba confirma que el archivo no presenta la cabecera
  SQLite en claro.
- La clave privada de firma cruza UniFFI como `ByteArray` Kotlin para persistirla.
  No se verifico borrado seguro de copias JVM/memoria; esto requiere redisenio y
  revision antes de produccion.
- Se implemento una fachada UniFFI propia sobre MLS-RS con el provider
  RustCrypto. No se valido el binding upstream `mls-rs-uniffi` ni su provider
  OpenSSL. Mantener la fachada, el almacenamiento, los bindings generados y la
  matriz ABI eleva la complejidad de mantenimiento.
- Solo se probo `CURVE25519_AES128` con credenciales MLS basicas; no se evaluaron
  otras suites, credenciales de JChat, extensiones MLS ni interoperabilidad con
  implementaciones externas.
- JChat aun debe definir ciclo de vida y reposicion de KeyPackages, orden y
  recuperacion de mensajes, autorizacion de miembros/dispositivos y sincronizacion
  offline. La POC no demuestra esas politicas ni su integracion con MLS-RS.
- Esta prueba no constituye auditoria criptografica ni evaluacion de
  interoperabilidad con otra implementacion MLS.

## Licencias y dependencias

- `Cargo.lock` contiene 177 paquetes. Las dependencias MLS-RS directas y
  `zeroize` declaran Apache-2.0 o MIT; `uniffi` declara MPL-2.0. Ocho paquetes
  UniFFI del grafo declaran MPL-2.0; tambien aparecen licencias BSD y
  MIT/Apache. El crate local de la POC no declara licencia.
- Android: Room 2.8.5, AndroidX SQLite 2.7.0, SQLCipher Android 4.21.0 y JNA
  5.19.1. La cadena incluye Room/SQLite/AndroidX Annotation; SQLCipher Android
  declara BSD-3-Clause y JNA permite LGPL-2.1-or-later o Apache-2.0.
- El grafo Android release tambien incluye Kotlin stdlib 2.2.10, JetBrains
  annotations 23.0.0, AndroidX Arch Core 2.2.0, Collection 1.5.0,
  Coroutines 1.8.1 y JSpecify 1.0.0, ademas de Room Common, SQLite Android y
  SQLite Framework. AndroidX, Kotlin y Coroutines declaran Apache-2.0;
  revisar avisos de cada artefacto junto con el SBOM final.
- Antes de distribuir, generar y revisar un SBOM de las dependencias efectivas
  de release, avisos de copyright y obligaciones de redistribucion. Los conteos
  de Cargo incluyen el grafo bloqueado y no sustituyen esa revision.

## Reproducir en Windows

Requisitos: Rust/Cargo, Android NDK, `cargo-ndk`, `uniffi-bindgen`, Android SDK
y un emulador/dispositivo. Desde la raiz del repositorio:

```powershell
Set-Location poc\mls-android
foreach ($abi in @("arm64-v8a", "armeabi-v7a", "x86_64", "x86")) {
    cargo ndk -t $abi -P 26 -o native-libs build --release
}
Set-Location ..\..
cargo build --manifest-path poc\mls-android\Cargo.toml --lib
Set-Location poc\mls-android
uniffi-bindgen generate --library target\debug\jchat_mls_android_poc.dll --language kotlin --out-dir generated
Set-Location ..\..
cargo test --manifest-path poc\mls-android\Cargo.toml --lib
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
.\app\gradlew.bat -p .\poc\mls-android\android --no-daemon :app:connectedDebugAndroidTest
Set-Location realtime
cargo test
```

La vinculacion Kotlin generada esta en `generated\uniffi`; regenerarla al cambiar
la interfaz UniFFI antes de compilar Android.
