#!/usr/bin/env bash
set -eu
. "$(dirname -- "${BASH_SOURCE[0]}")/common.sh"

initialize_nginx_directories
assert_nginx_stopped
assert_nginx_ports_available
run_nginx -t
run_nginx

for _ in $(seq 1 50); do
    if pid="$(nginx_master_pid)"; then
        printf 'NGINX de JChat iniciado en el puerto 8080 (PID %s).\n' "$pid"
        exit 0
    fi
    sleep 0.1
done

printf 'NGINX no creo un PID valido. Revisa %s/logs/error.log.\n' "$NGINX_ROOT" >&2
exit 1
