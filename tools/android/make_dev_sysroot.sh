#!/usr/bin/env bash
# Assembles a DEVELOPMENT x86-64 sysroot for running plugin-host under
# qemu-x86_64 (gates G2 and G3). It copies this PC's own glibc, libstdc++,
# libgcc_s and zlib, so the phone runs exactly the libraries gate G1 ran on.
# It is not the app's final sysroot: that one is built from verified
# distribution packages ("Sysroot plan").
#
# usage: make_dev_sysroot.sh OUT_DIR NSS_MODULE [GUEST_HOME GUEST_UID]
#   OUT_DIR     empty folder to fill (created if missing)
#   NSS_MODULE  built libnss_orcahost.so.2 (native/plugin-host)
#   GUEST_HOME, GUEST_UID
#               optional: write etc/passwd and etc/group for this uid (the
#               app writes its own at runtime instead)
#
# Name resolution: nsswitch.conf is "hosts: files orcahost" and resolv.conf
# is empty, so every lookup goes to the app through plugin-host
# (dns_query/dns_answer).
set -euo pipefail

if [ $# -ne 2 ] && [ $# -ne 4 ]; then
  sed -n '2,17p' "$0" >&2
  exit 64
fi
OUT=$1 NSS=$2

LIBDIR=/usr/lib
LIBS=(ld-linux-x86-64.so.2 libc.so.6 libm.so.6 libpthread.so.0 libdl.so.2
      libstdc++.so.6 libgcc_s.so.1 libz.so.1)

if [ -e "$OUT" ] && [ -n "$(ls -A "$OUT" 2>/dev/null)" ]; then
  echo "make_dev_sysroot: $OUT is not empty" >&2
  exit 1
fi
[ -f "$NSS" ] || { echo "make_dev_sysroot: no NSS module at $NSS" >&2; exit 1; }
mkdir -p "$OUT/lib64" "$OUT/usr/lib" "$OUT/etc/ssl/certs" "$OUT/etc/pki/tls/certs"

for lib in "${LIBS[@]}"; do
  cp -L "$LIBDIR/$lib" "$OUT/usr/lib/$lib"
done
# plugin-host's PT_INTERP is /lib64/ld-linux-x86-64.so.2.
cp -L "$LIBDIR/ld-linux-x86-64.so.2" "$OUT/lib64/ld-linux-x86-64.so.2"
cp -L "$NSS" "$OUT/usr/lib/libnss_orcahost.so.2"

# Public CA bundle at the paths common TLS stacks look for.
CA=/etc/ssl/certs/ca-certificates.crt
cp -L "$CA" "$OUT/etc/ssl/certs/ca-certificates.crt"
cp -L "$CA" "$OUT/etc/ssl/cert.pem"
cp -L "$CA" "$OUT/etc/pki/tls/certs/ca-bundle.crt"

: > "$OUT/etc/resolv.conf"
printf 'hosts: files orcahost\n' > "$OUT/etc/nsswitch.conf"
printf '127.0.0.1 localhost\n::1 localhost\n' > "$OUT/etc/hosts"
if [ $# -eq 4 ]; then
  printf 'guest:x:%s:%s::%s:/bin/sh\n' "$4" "$4" "$3" > "$OUT/etc/passwd"
  printf 'guest:x:%s:\n' "$4" > "$OUT/etc/group"
fi

{
  echo "# Development sysroot from $(uname -n) on $(date -u +%Y-%m-%dT%H:%M:%SZ)"
  for lib in "${LIBS[@]}"; do
    src=$(readlink -f "$LIBDIR/$lib")
    pkg=$(pacman -Qo "$src" 2>/dev/null | awk '{print $(NF-1)"-"$NF}' || echo unknown)
    echo "$(sha256sum "$OUT/usr/lib/$lib" | cut -d' ' -f1)  usr/lib/$lib  <- $src ($pkg)"
  done
  echo "$(sha256sum "$OUT/usr/lib/libnss_orcahost.so.2" | cut -d' ' -f1)  usr/lib/libnss_orcahost.so.2  <- $NSS"
  echo "$(sha256sum "$OUT/etc/ssl/certs/ca-certificates.crt" | cut -d' ' -f1)  etc/ssl/certs/ca-certificates.crt  <- $CA"
} > "$OUT/MANIFEST.txt"

du -sh "$OUT" | cut -f1 | sed 's/^/size: /'
