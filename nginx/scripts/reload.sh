#!/usr/bin/env bash
set -eu
. "$(dirname -- "${BASH_SOURCE[0]}")/common.sh"

assert_nginx_running
run_nginx -t
run_nginx -s reload
printf 'Configuracion de NGINX recargada.\n'
