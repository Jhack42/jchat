#!/usr/bin/env bash
set -eu
. "$(dirname -- "${BASH_SOURCE[0]}")/common.sh"

initialize_nginx_directories
run_nginx -t
