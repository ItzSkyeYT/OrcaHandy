#!/usr/bin/env bash
# Builds native/plugin-host and runs its protocol selftest against the fake
# plugin, natively and, when qemu-x86_64 is installed, under the emulator.
# Needs no network, no Bambu binary and no credentials.
set -euo pipefail

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
BUILD_DIR="${PLUGIN_HOST_BUILD_DIR:-$ROOT/native/plugin-host/build}"

if [ "$(uname -m)" != x86_64 ]; then
  echo "plugin-host builds on x86-64 Linux only; skipped on $(uname -m)"
  exit 0
fi

cmake -S "$ROOT/native/plugin-host" -B "$BUILD_DIR" -DCMAKE_BUILD_TYPE=RelWithDebInfo >/dev/null
cmake --build "$BUILD_DIR"

python3 "$ROOT/tools/plugin_host.py" selftest \
  --host "$BUILD_DIR/plugin-host" \
  --fake "$BUILD_DIR/libfake_bambu_networking.so" \
  --nss "$BUILD_DIR/libnss_orcahost.so.2"

if command -v qemu-x86_64 >/dev/null 2>&1; then
  python3 "$ROOT/tools/plugin_host.py" selftest \
    --host "$BUILD_DIR/plugin-host" \
    --fake "$BUILD_DIR/libfake_bambu_networking.so" \
    --nss "$BUILD_DIR/libnss_orcahost.so.2" \
    --runner qemu-x86_64
else
  echo "qemu-x86_64 is not installed: the emulated selftest was skipped"
fi
