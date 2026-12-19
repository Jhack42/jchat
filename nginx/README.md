# NGINX para JChat

Esta configuracion independiente vive en `nginx/` y enruta:

- `/` reenvía la aplicación Next.js a `127.0.0.1:3016`.
- El proxy `/` conserva `Upgrade` y `Connection` para el HMR de Next.js.
- `/nginx/` sirve el panel de estado `html/index.html`.
- `/web/` redirige a `/`.
- `/bak/{ruta}` a Quarkus en `127.0.0.1:9016`, quitando `/bak` antes de
  reenviar; por ejemplo, `/bak/api/auth/login` llega a Quarkus como
  `/api/auth/login`.
- La web solicita el perfil público mediante `/bak/api/public/server-profile`
  y su imagen mediante `/bak/api/public/server-profile/image`; ambas rutas
  llegan a Quarkus sin el prefijo `/bak`.
- `/api/{ruta}` a Quarkus sin cambiar la ruta, para mantener compatibilidad
  con clientes existentes. La web nueva usa `/bak/api/...`.
- `/api/mobile/identities/{ruta}` se reescribe como
  `/api/identities/{ruta}` y va directamente a Quarkus en `127.0.0.1:9016`.
  Android usa este prefijo para que sus llamadas de identidad no dependan del
  proceso Next.js.
- Las rutas implementadas por Next.js bajo `/api/status` y los prefijos
  `/api/auth/`, `/api/admin/`, `/api/federation/`, `/api/identities/` y
  `/api/public/` se enrutan a Next.js en `127.0.0.1:3016`. Esos Route Handlers
  consumen Quarkus internamente mediante `/bak/api/...`; no deben reenviarse
  directamente a Quarkus desde el navegador. El prefijo móvil anterior es una
  excepción explícita que evita Next.js.
- `/ws` al endpoint WebSocket Rust y `/ws/{ruta}` a las rutas HTTP de Rust en
  `127.0.0.1:9020`, quitando `/ws` de estas ultimas.
- Escucha en HTTP `8080` para `jchat.jakdev.com`; el panel de diagnostico
  esta disponible en `/__health/diagnostics`.

La señalización de llamadas implementada en Rust reutiliza el mismo `/ws`; esta
fase no requiere ni añade rutas NGINX nuevas. Tampoco se configuró TURN aún,
por lo que no hay cambios de puertos multimedia en esta etapa.

La configuracion principal es `conf/nginx.conf`; incluye el sitio en
`sites/jchat.conf`. El `map` esta en contexto `http`, fuera de `server`.
Los PID, logs y temporales usan rutas relativas al prefijo de este directorio.
Los scripts siempre pasan ese prefijo, asi que no hace falta ejecutar NGINX
desde su directorio de instalacion ni agregarlo al `PATH` en Windows.

## Requisitos y binarios

- Inicia Quarkus en `9016` y Rust en `9020`. Next.js se ejecuta por separado;
  NGINX publica la aplicación y sus recursos de desarrollo desde `3016`.
- Configura Android con el origen de NGINX (por ejemplo
  `http://<IP-LAN>:8080`): `/api/...` y `/api/mobile/identities/...` llegan
  directamente a Quarkus, y `/ws` se actualiza a WebSocket hacia Rust. No
  configures la app con los puertos directos `9016` o `9020`. En producción, usa
  el dominio HTTPS para que Android conecte por WSS.
- Configura `web/.env` con `NGINX_API_URL=http://127.0.0.1:8080`. Es el
  origen al que el servidor Next.js llama para llegar a Quarkus mediante
  `/bak/api/...`; no apuntes la web directamente a Quarkus.
- Usa una distribucion **nativa** de NGINX para cada sistema operativo; no
  compartas el ejecutable de Windows con Ubuntu ni a la inversa.
- No se versiona ningun binario. Descarga NGINX desde
  <https://nginx.org/en/download.html> y extrae todo el ZIP de Windows en
  `nginx/bin/windows/` (debe quedar `nginx/bin/windows/nginx.exe` junto con los
  archivos de su distribucion).
- En Ubuntu puedes usar el binario nativo instalado por el paquete `nginx`
  (los scripts lo localizan en `PATH`) o colocar un ejecutable Linux compatible
  en `nginx/bin/linux/nginx`. Los scripts buscan esa ruta primero. No uses un
  `nginx.exe` de Windows.
- Los scripts de Ubuntu usan Bash y `ss` (paquete `iproute2`) para comprobar el
  puerto de escucha.

## Windows PowerShell

Desde la carpeta `jchat\nginx`:

```powershell
.\scripts\test.ps1
.\scripts\start.ps1
.\scripts\reload.ps1
.\scripts\stop.ps1
```

Si la politica de ejecucion bloquea los scripts, ejecuta cada uno con
`powershell -ExecutionPolicy Bypass -File .\scripts\test.ps1` (cambia el nombre
del script segun corresponda). `start.ps1` valida la configuracion, comprueba
que el puerto `8080` este libre y evita iniciar una segunda instancia de este
proyecto.

Tambien puedes invocar el binario directamente desde esta carpeta. Conserva
`-p` y `-c` para que las rutas de la configuracion, logs y temporales sigan
siendo locales:

```powershell
$prefix = (Get-Location).Path.Replace('\', '/') + '/'
.\bin\windows\nginx.exe -p $prefix -c conf/nginx.conf -t
.\bin\windows\nginx.exe -p $prefix -c conf/nginx.conf
.\bin\windows\nginx.exe -p $prefix -c conf/nginx.conf -s reload
.\bin\windows\nginx.exe -p $prefix -c conf/nginx.conf -s quit
```

## Ubuntu

Desde la carpeta `jchat/nginx`, con NGINX del sistema disponible en `PATH` o
un binario ejecutable en `bin/linux/nginx`:

```bash
bash scripts/test.sh
bash scripts/start.sh
bash scripts/reload.sh
bash scripts/stop.sh
```

Por ejemplo, para instalar el paquete nativo de Ubuntu:

```bash
sudo apt update
sudo apt install nginx
```

Esto es una opcion de provisionamiento del binario; la configuracion, PID, logs
y temporales que controlan estos scripts permanecen dentro del proyecto.
Para usar un binario propio, colocalo en `bin/linux/nginx` y dale permiso de
ejecucion con `chmod +x bin/linux/nginx`.

## Panel de diagnóstico

El panel `html/index.html` se publica en `http://localhost:8080/nginx/` y
tambien en `http://localhost:8080/__health/diagnostics`; se actualiza cada 15
segundos. La aplicacion web se publica en `http://localhost:8080/` y Next.js
escucha en `127.0.0.1:3016`. `/web/` conserva compatibilidad como redireccion
a `/`.

- NGINX se comprueba mediante `GET /__health/nginx`.
- Quarkus se sondea mediante `/__health/backend`.
- Rust se comprueba con su endpoint real `/health/ready`, publicado por NGINX
  como `/__health/gateway`.

El sondeo de Quarkus solo verifica conectividad HTTP; no consulta su estado de
base de datos ni publica datos administrativos.

## Puertos, pruebas y Cloudflare Tunnel

Antes de iniciar, el puerto `8080` debe estar libre para NGINX. Quarkus y Rust
deben escuchar en `9016` y `9020`.

Windows:

```powershell
Get-NetTCPConnection -State Listen -LocalPort 8080,9016,9020 -ErrorAction SilentlyContinue
Test-NetConnection 127.0.0.1 -Port 9016
Test-NetConnection 127.0.0.1 -Port 9020
```

Antes de iniciar NGINX, que no aparezca `8080` es lo esperado; Quarkus y Rust
deben estar escuchando.

Ubuntu:

```bash
sudo ss -ltnp 'sport = :8080'
sudo ss -ltnp 'sport = :9016'
sudo ss -ltnp 'sport = :9020'
```

Antes de arrancar NGINX, `8080` debe estar libre; `9016` y `9020` deben tener
listeners de Quarkus y Rust. Comprueba el panel de diagnostico y las sondas:

```bash
curl -i http://127.0.0.1:8080/
curl -i http://127.0.0.1:8080/nginx/
curl -i http://127.0.0.1:8080/
curl -i http://127.0.0.1:8080/__health/diagnostics
curl -i http://127.0.0.1:8080/__health/nginx
curl -i http://127.0.0.1:8080/__health/backend
curl -i http://127.0.0.1:8080/__health/gateway
```

`/__health/gateway` debe responder `200` y `ready`. La sonda de Quarkus puede
responder `404` cuando no define un recurso raiz; eso confirma que el upstream
respondio. `502` o `504` indican un problema al contactar al upstream. Para
diagnosticar, consulta `logs/error.log` y `logs/access.log`.

Para probar desde otro equipo de la LAN, usa la IP del equipo que ejecuta
JChat con el puerto `8080` y permite ese puerto en el Firewall de Windows para
la red privada. En Android no uses `127.0.0.1`: esa direccion apunta al propio
telefono.

Configura el hostname del tunel de Cloudflare para que el origen sea
`http://127.0.0.1:8080`, por ejemplo. `cloudflared` establece `CF-Visitor` y
NGINX usa ese valor para preservar el esquema publico al reenviar solicitudes
a Quarkus:

```yaml
ingress:
  - hostname: jchat.jakdev.com
    service: http://127.0.0.1:8080
  - service: http_status:404
```

Cloudflare Tunnel termina la conexion publica y reenvia HTTP a NGINX. No
expongas directamente los puertos `9016` ni `9020` a Internet. La configuracion
local no termina TLS; revisa que la politica SSL/TLS de Cloudflare corresponda
al origen HTTP del tunel.

Al usar `pnpm dev` a traves del tunel, crea en Cloudflare una regla de cache que
omita la cache para `jchat.jakdev.com/_next/*`. Los chunks y el WebSocket de HMR
cambian durante el desarrollo y no deben servirse desde una copia guardada.
NGINX envía `Cache-Control: no-store` y `Cloudflare-CDN-Cache-Control: no-store`
para esa ruta; una regla de Edge Cache TTL puede prevalecer sobre esos headers.
