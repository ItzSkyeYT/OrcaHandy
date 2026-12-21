#!/usr/bin/env bash
# Builds the guest for a release: the x86-64 Linux files that run Bambu's plugin under the emulator.
#
# The libraries are Ubuntu 24.04's own, unmodified (Bambu builds its Linux plugin for it): apt fetches them from
# Ubuntu's snapshot of SNAPSHOT and checks their signatures, so the same files come out every time. plugin-host is
# compiled in the same container, against the same libraries, and tested with the fake plugin before anything is kept.
#
# usage: make_guest.sh OUT_DIR
#   OUT_DIR   empty folder; gets
#               sysroot/        for stage_emulator.sh (libraries, CA certificates, MANIFEST.txt with every version)
#               plugin-host     for stage_emulator.sh, stripped
#               licences/       each package's own copyright file
#               sources/        the libraries' source packages, with SOURCES=1 (a release publishes glibc's)
# Needs podman (or docker, with ENGINE=docker) and the internet; about 400 MB while it runs.
# make_dev_sysroot.sh is the quick one for development, from this machine's own libraries.
set -euo pipefail

if [ $# -ne 1 ]; then
  sed -n '2,16p' "$0" >&2
  exit 64
fi
OUT=$(realpath -m "$1")
REPO=$(cd "$(dirname "$0")/../.." && pwd)
ENGINE=${ENGINE:-podman}
IMAGE=${IMAGE:-docker.io/library/ubuntu:24.04}
SNAPSHOT=${SNAPSHOT:-20261220T000000Z}

if [ -e "$OUT" ] && [ -n "$(ls -A "$OUT" 2>/dev/null)" ]; then
  echo "make_guest: $OUT is not empty" >&2
  exit 1
fi
mkdir -p "$OUT"

"$ENGINE" run --rm -i --memory=2g --pull=missing -e SNAPSHOT="$SNAPSHOT" -e SOURCES="${SOURCES:-}" \
  -v "$REPO/native/plugin-host:/src:ro" -v "$REPO/tools:/tools:ro" -v "$OUT:/out" "$IMAGE" bash -s <<'EOF'
set -euo pipefail
export DEBIAN_FRONTEND=noninteractive
log() { echo "== $*"; }

log "packages, from Ubuntu's snapshot of $SNAPSHOT"
# The snapshot service is https only, and the image has no certificates yet.
apt-get update -qq
apt-get install -y -qq --no-install-recommends ca-certificates >/dev/null
[ -z "$SOURCES" ] || sed -i 's/^Types: deb$/Types: deb deb-src/' /etc/apt/sources.list.d/ubuntu.sources
echo "APT::Snapshot \"$SNAPSHOT\";" > /etc/apt/apt.conf.d/50snapshot
apt-get update -qq
apt-get install -y -qq --no-install-recommends --allow-downgrades g++ cmake ninja-build python3 >/dev/null

PACKAGES="libc6 libstdc++6 libgcc-s1 zlib1g ca-certificates gcc-14-base"
mkdir -p /debs /x && chmod 777 /debs && cd /debs
apt-get download -qq $PACKAGES
for deb in *.deb; do dpkg-deb -x "$deb" /x; done

log "the libraries"
S=/out/sysroot
mkdir -p $S/lib64 $S/usr/lib $S/etc/ssl/certs $S/etc/pki/tls/certs /out/licences
LIBS="ld-linux-x86-64.so.2 libc.so.6 libm.so.6 libpthread.so.0 libdl.so.2 libstdc++.so.6 libgcc_s.so.1 libz.so.1"
for lib in $LIBS; do cp -L "/x/usr/lib/x86_64-linux-gnu/$lib" "$S/usr/lib/$lib"; done
cp "$S/usr/lib/ld-linux-x86-64.so.2" "$S/lib64/"
# The CA bundle, as update-ca-certificates puts it together, at the paths TLS libraries look for.
for crt in /x/usr/share/ca-certificates/mozilla/*.crt; do cat "$crt"; echo; done > $S/etc/ssl/certs/ca-certificates.crt
cp $S/etc/ssl/certs/ca-certificates.crt $S/etc/ssl/cert.pem
cp $S/etc/ssl/certs/ca-certificates.crt $S/etc/pki/tls/certs/ca-bundle.crt
# Every lookup goes to the app, through plugin-host (libnss_orcahost).
: > $S/etc/resolv.conf
printf 'hosts: files orcahost\n' > $S/etc/nsswitch.conf
printf '127.0.0.1 localhost\n::1 localhost\n' > $S/etc/hosts

log "plugin-host"
cmake -S /src -B /build -G Ninja -DCMAKE_BUILD_TYPE=Release -DCMAKE_C_FLAGS=-ffile-prefix-map=/src=. \
  -DCMAKE_CXX_FLAGS=-ffile-prefix-map=/src=. >/dev/null
cmake --build /build
strip -o /out/plugin-host /build/plugin-host
strip -o $S/usr/lib/libnss_orcahost.so.2 /build/libnss_orcahost.so.2
chmod 755 /out/plugin-host

{
  echo "# The guest's libraries: Ubuntu 24.04's own packages, unmodified (snapshot.ubuntu.com, $SNAPSHOT)."
  echo "# Package, version, source package, and the .deb's SHA-256:"
  for deb in *.deb; do
    echo "$(dpkg-deb -f "$deb" Package) $(dpkg-deb -f "$deb" Version)  source: $(dpkg-deb --showformat='${source:Package} ${source:Version}' -W "$deb")  $(sha256sum "$deb" | cut -d' ' -f1)"
  done
  echo "# Files:"
  (cd $S && find . -type f ! -name MANIFEST.txt | sort | sed 's|^\./||' | xargs sha256sum)
} > $S/MANIFEST.txt
for p in $PACKAGES; do
  f=/x/usr/share/doc/$p/copyright
  [ -f "$f" ] && cp -L "$f" "/out/licences/$p.txt" || true
done

log "tests with the fake plugin, on the libraries just packed"
runner="$S/lib64/ld-linux-x86-64.so.2 --library-path $S/usr/lib"
python3 /tools/plugin_host.py selftest --host /out/plugin-host --fake /build/libfake_bambu_networking.so \
  --nss $S/usr/lib/libnss_orcahost.so.2 --runner "$runner"

if [ -n "$SOURCES" ]; then
  log "source packages"
  mkdir -p /out/sources && cd /out/sources
  for deb in /debs/*.deb; do dpkg-deb --showformat='${source:Package}=${source:Version}\n' -W "$deb"; done | sort -u |
    while read -r src; do apt-get source --download-only -qq "$src"; done
fi
EOF

sed -n '1,9p' "$OUT/sysroot/MANIFEST.txt"
du -sh "$OUT/sysroot" "$OUT/plugin-host"
