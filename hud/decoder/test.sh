#!/usr/bin/env bash
# SPDX-License-Identifier: MIT
# SPDX-FileCopyrightText: 2026 Dakuaisu
# Checks the decoder against the golden vectors on this computer, as C11 and as C99. Needs cc and python3, and no board.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
for tool in cc python3; do
  command -v "$tool" > /dev/null || { echo "BLOCKED: $tool missing" >&2; exit 2; }
done
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

python3 "$HERE/test/vectors_to_c.py" "$HERE/../vectors/open-hud-v1.json" > "$WORK/vectors.inc"
for standard in c11 c99; do
  cc -std=$standard -Wall -Wextra -Werror -pedantic -I "$HERE" -I "$WORK" \
    "$HERE/open_hud.c" "$HERE/test/test_open_hud.c" -o "$WORK/test-$standard"
  "$WORK/test-$standard"
done
echo "OPEN HUD DECODER PASSED"
