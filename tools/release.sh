#!/usr/bin/env bash
# Builds a signed OrcaHandy release APK, with Bambu Cloud, and optionally a
# draft GitHub release for it.
#
# usage: tools/release.sh STAGE_DIR [--publish]
#   STAGE_DIR  tools/android/stage_emulator.sh output (the emulator and guest)
#   --publish  also create a *draft* GitHub release vVERSION with the APK and
#              docs/release-notes/VERSION.md (review and publish it on GitHub)
#
# Signing: a properties file outside the repository (storeFile, storePassword,
# keyAlias, keyPassword), by default ~/.config/orcahandy/keystore.properties,
# or ORCAHANDY_SIGNING=<file>. GRADLE=<command> overrides ./gradlew (for
# example a memory-capped wrapper).
#
# Releases are built here rather than on GitHub Actions until the x86-64 guest
# can be built from verified packages in CI.
set -euo pipefail

if [ $# -lt 1 ] || [ $# -gt 2 ]; then
  sed -n '2,16p' "$0" >&2
  exit 64
fi
STAGE=$1
PUBLISH=${2:-}
ROOT=$(cd "$(dirname "$0")/.." && pwd)
SIGNING=${ORCAHANDY_SIGNING:-$HOME/.config/orcahandy/keystore.properties}
GRADLE=${GRADLE:-"$ROOT/gradlew"}

[ -f "$SIGNING" ] || { echo "release: no signing properties at $SIGNING" >&2; exit 1; }
[ -f "$STAGE/assets/guest/guest.zip" ] || { echo "release: $STAGE is not an emulator stage" >&2; exit 1; }
VERSION=$(sed -n 's/^ *versionName = "\(.*\)"/\1/p' "$ROOT/app/build.gradle.kts")
NOTES="$ROOT/docs/release-notes/$VERSION.md"
[ "$PUBLISH" != "--publish" ] || [ -f "$NOTES" ] || { echo "release: write $NOTES first" >&2; exit 1; }

(cd "$ROOT" && $GRADLE -q :core:testAndroidHostTest :app:testDebugUnitTest :app:assembleRelease \
  -Porcahandy.emulatorDir="$STAGE" -Porcahandy.signing="$SIGNING")

OUT="$ROOT/build/release/OrcaHandy-$VERSION.apk"
mkdir -p "$(dirname "$OUT")"
cp "$ROOT/app/build/outputs/apk/release/app-release.apk" "$OUT"
APKSIGNER=$(ls -d "${ANDROID_HOME:-$HOME/Android/Sdk}"/build-tools/*/ | sort -V | tail -1)apksigner
"$APKSIGNER" verify --print-certs "$OUT" | grep -m1 'SHA-256'
sha256sum "$OUT"

if [ "$PUBLISH" = "--publish" ]; then
  gh release create "v$VERSION" "$OUT" --draft --title "OrcaHandy $VERSION" --notes-file "$NOTES"
fi
