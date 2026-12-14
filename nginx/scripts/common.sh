#!/usr/bin/env bash

NGINX_SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
NGINX_ROOT="$(cd -- "$NGINX_SCRIPT_DIR/.." && pwd)"
NGINX_PREFIX="$NGINX_ROOT/"
NGINX_CONFIG="conf/nginx.conf"
NGINX_PID_FILE="$NGINX_ROOT/logs/nginx.pid"

if [ -x "$NGINX_ROOT/bin/linux/nginx" ]; then
    NGINX_BIN="$NGINX_ROOT/bin/linux/nginx"
elif [ -x "$NGINX_ROOT/bin/nginx" ]; then
    NGINX_BIN="$NGINX_ROOT/bin/nginx"
elif command -v nginx >/dev/null 2>&1; then
    NGINX_BIN="$(command -v nginx)"
else
    printf 'No se encontro NGINX. Instala el paquete nativo de Ubuntu o coloca el binario Linux en nginx/bin/linux/nginx.\n' >&2
    return 1
fi

initialize_nginx_directories() {
    mkdir -p "$NGINX_ROOT/logs" \
        "$NGINX_ROOT/temp/client_body" \
        "$NGINX_ROOT/temp/proxy" \
        "$NGINX_ROOT/temp/fastcgi" \
        "$NGINX_ROOT/temp/uwsgi" \
        "$NGINX_ROOT/temp/scgi"
}

run_nginx() {
    "$NGINX_BIN" -p "$NGINX_PREFIX" -c "$NGINX_CONFIG" "$@"
}

nginx_master_pid() {
    if [ ! -f "$NGINX_PID_FILE" ]; then
        return 1
    fi

    local pid
    pid="$(tr -d '[:space:]' < "$NGINX_PID_FILE")"
    case "$pid" in
        '')
            rm -f -- "$NGINX_PID_FILE"
            return 1
            ;;
        *[!0-9]*)
            printf 'El archivo PID de NGINX no es valido: %s\n' "$NGINX_PID_FILE" >&2
            return 2
            ;;
    esac

    if kill -0 "$pid" 2>/dev/null; then
        local process_name
        process_name="$(ps -p "$pid" -o comm= | tr -d '[:space:]')"
        if [ "$process_name" != nginx ]; then
            printf 'El PID guardado (%s) pertenece a %s, no a NGINX. No se enviara ninguna senal.\n' "$pid" "$process_name" >&2
            return 2
        fi
        printf '%s\n' "$pid"
        return 0
    fi

    rm -f -- "$NGINX_PID_FILE"
    return 1
}

assert_nginx_stopped() {
    local pid
    if pid="$(nginx_master_pid)"; then
        printf 'La instancia de NGINX de este proyecto ya esta activa (PID %s).\n' "$pid" >&2
        return 1
    else
        local status=$?
        [ "$status" -eq 1 ]
    fi
}

assert_nginx_running() {
    local pid
    if ! pid="$(nginx_master_pid)"; then
        printf 'No hay una instancia activa de NGINX para este proyecto.\n' >&2
        return 1
    fi
}

assert_nginx_ports_available() {
    for port in 8080; do
        if command -v ss >/dev/null 2>&1 && [ -n "$(ss -H -ltn "sport = :$port")" ]; then
            printf 'El puerto TCP %s ya esta ocupado. No se iniciara otra instancia.\n' "$port" >&2
            return 1
        fi
    done
}
