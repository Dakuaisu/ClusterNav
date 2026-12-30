#!/bin/sh
set -eu
exec uv run --script "$(dirname "$0")/build_hazard_pack.py" "$@"
