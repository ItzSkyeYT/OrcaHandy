#!/usr/bin/env bash
# Stages the emulator and guest files for the app build (gate G3).
#
# usage: stage_emulator.sh OUT_DIR QEMU SYSROOT PLUGIN_HOST CERT_DIR
#   OUT_DIR      empty folder outside the repository; pass it to Gradle as
#                -Porcahandy.emulatorDir=OUT_DIR
#   QEMU         tools/android/build_qemu_user.sh output (out/qemu-x86_64)
#   SYSROOT      tools/android/make_dev_sysroot.sh output (without passwd)
#   PLUGIN_HOST  native/plugin-host build (plugin-host)
#   CERT_DIR     folder with OrcaSlicer's public slicer_base64.cer and printer.cer
#
# Produces OUT_DIR/jniLibs/arm64-v8a/libqemu_x86_64.so and
# OUT_DIR/assets/guest/guest.zip (+ guest.version). Bambu's plugin is never
# staged: the app gets it separately (rule 1).
set -euo pipefail

if [ $# -ne 5 ]; then
  sed -n '2,15p' "$0" >&2
  exit 64
fi
OUT=$1 QEMU=$2 SYSROOT=$3 PLUGIN_HOST=$4 CERT_DIR=$5

if [ -e "$OUT" ] && [ -n "$(ls -A "$OUT" 2>/dev/null)" ]; then
  echo "stage_emulator: $OUT is not empty" >&2
  exit 1
fi
for f in "$QEMU" "$PLUGIN_HOST" "$CERT_DIR/slicer_base64.cer" "$CERT_DIR/printer.cer" \
         "$SYSROOT/lib64/ld-linux-x86-64.so.2" "$SYSROOT/usr/lib/libnss_orcahost.so.2"; do
  [ -f "$f" ] || { echo "stage_emulator: missing $f" >&2; exit 1; }
done
if find "$SYSROOT" \( -name 'libbambu*' -o -name 'libBambuSource*' -o -name '*.key' \) | grep -q . \
   || grep -rlq 'PRIVATE KEY' "$SYSROOT" "$CERT_DIR"; then
  echo "stage_emulator: the guest files must not contain Bambu binaries or private keys" >&2
  exit 1
fi

mkdir -p "$OUT/jniLibs/arm64-v8a" "$OUT/assets/guest"
cp "$QEMU" "$OUT/jniLibs/arm64-v8a/libqemu_x86_64.so"

python3 -I - "$OUT/assets/guest/guest.zip" "$SYSROOT" "$PLUGIN_HOST" "$CERT_DIR" <<'EOF'
import os, sys, zipfile
out, sysroot, plugin_host, cert_dir = sys.argv[1:]
entries = []
for root, dirs, files in os.walk(sysroot):
    dirs.sort()
    for name in sorted(files):
        path = os.path.join(root, name)
        entries.append((path, "sysroot/" + os.path.relpath(path, sysroot)))
entries.append((plugin_host, "plugin-host"))
for name in ("slicer_base64.cer", "printer.cer"):
    entries.append((os.path.join(cert_dir, name), "cert/" + name))
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
    for path, arc in entries:
        info = zipfile.ZipInfo(arc, date_time=(2026, 1, 1, 0, 0, 0))
        info.compress_type = zipfile.ZIP_DEFLATED
        info.external_attr = (0o755 if arc == "plugin-host" else 0o644) << 16
        with open(path, "rb") as f:
            z.writestr(info, f.read())
print(f"guest.zip: {len(entries)} files")
EOF
sha256sum "$OUT/assets/guest/guest.zip" | cut -d' ' -f1 > "$OUT/assets/guest/guest.version"
ls -l "$OUT/jniLibs/arm64-v8a" "$OUT/assets/guest"
