#!/usr/bin/env bash
# SPDX-License-Identifier: MIT
# SPDX-FileCopyrightText: 2026 Dakuaisu
# Compiles the reference firmware, with PlatformIO if it is installed and in a container otherwise. It runs nothing on a
# board. Nothing is written into this folder.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ENVIRONMENT=esp32c3_gc9a01
if command -v pio > /dev/null; then
  PLATFORMIO_BUILD_DIR="$(mktemp -d)" pio run -d "$HERE" -e "$ENVIRONMENT"
elif command -v docker > /dev/null && docker info > /dev/null 2>&1; then
  # The toolchain, about 2.3 GB, stays in a volume: docker volume rm ohud-platformio
  # PlatformIO wants to write into the project, so it gets a copy.
  docker run --rm --cpus "${OHUD_CPUS:-4}" -v "$HERE/..:/hud:ro" -v ohud-platformio:/root/.platformio \
    -e PLATFORMIO_BUILD_DIR=/tmp/ohud-build -e PLATFORMIO_LIBDEPS_DIR=/root/.platformio/ohud-libdeps \
    python:3.12-slim sh -c "cp -r /hud /tmp/hud && cd /tmp/hud/firmware \
      && pip install --quiet --root-user-action=ignore --disable-pip-version-check platformio==6.2.0 \
      && pio run -e $ENVIRONMENT && pio pkg list -e $ENVIRONMENT"
else
  echo "BLOCKED: neither PlatformIO nor a running Docker (pip install platformio)" >&2
  exit 2
fi
