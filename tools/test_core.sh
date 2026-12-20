#!/usr/bin/env bash
set -euo pipefail

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
if [ -z "${GRADLE_BIN:-}" ]; then
  if [ -x "$ROOT/gradlew" ]; then
    GRADLE_BIN="$ROOT/gradlew"
  else
    GRADLE_BIN=gradle
  fi
fi

if ! command -v "$GRADLE_BIN" >/dev/null 2>&1; then
  echo "Gradle is not on PATH. Set GRADLE_BIN to a local Gradle launcher." >&2
  exit 2
fi

cd "$ROOT"
# Offline by default so a routine run never downloads anything. After a
# dependency change, or on a fresh machine, run once with ORCA_GRADLE_ONLINE=1.
OFFLINE=--offline
if [ "${ORCA_GRADLE_ONLINE:-0}" = "1" ]; then OFFLINE=; fi
"$GRADLE_BIN" $OFFLINE :core:testAndroidHostTest
