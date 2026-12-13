#!/usr/bin/env bash
set -eu
. "$(dirname -- "${BASH_SOURCE[0]}")/common.sh"

assert_nginx_running
run_nginx -s quit
printf 'Se solicito el apagado ordenado de NGINX.\n'
