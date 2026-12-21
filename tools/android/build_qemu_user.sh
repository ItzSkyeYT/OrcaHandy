#!/usr/bin/env bash
# Builds qemu-x86_64 (QEMU linux-user, x86-64 guests only) for arm64 Android
# with the NDK, following Termux's recipe (gate G2).
#
# usage: build_qemu_user.sh WORK_DIR [NDK_DIR]
#   WORK_DIR  build folder outside the repository (downloads, sources, output)
#   NDK_DIR   default: $ANDROID_NDK_HOME, else ~/Android/Sdk/ndk/29.0.13113456
#
# Output: WORK_DIR/out/qemu-x86_64, a PIE for Android API 28+ that needs only
# the device's libc.so and libm.so (glib, pcre2, libffi and libintl are linked
# in statically). WORK_DIR's own path ends up inside it (assertions, glib's
# folders), so a release is built in one that says nothing about the machine:
#   bwrap --ro-bind / / --dev /dev --proc /proc --tmpfs /tmp \
#     --bind <folder on disk> /tmp/orcahandy-qemu --ro-bind <NDK> /tmp/ndk \
#     --ro-bind tools /tmp/tools --setenv HOME /tmp \
#     bash /tmp/tools/android/build_qemu_user.sh /tmp/orcahandy-qemu /tmp/ndk
#
# Inputs are pinned: QEMU and glib tarballs by SHA-256 (the hashes Termux's
# recipes use), Termux's patches vendored in tools/android/patches/termux at
# termux-packages d1cb770 (see tools/android/patches/README.md), and meson's
# own wraps (pcre2, libffi, proxy-libintl) by the hashes in glib's wrap files.
set -euo pipefail

if [ $# -lt 1 ]; then
  sed -n '2,22p' "$0" >&2
  exit 64
fi

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
WORK=$(realpath -m "$1")
NDK=${2:-${ANDROID_NDK_HOME:-$HOME/Android/Sdk/ndk/29.0.13113456}}
API=28 # first API level whose Bionic has iconv, which glib needs

QEMU_VERSION=11.1.4
QEMU_SHA256=2ec793f6eb71425797906837e05f7539df2ba580810d5bcfcbb06f2dc9b07458
GLIB_VERSION=2.90.2
GLIB_SHA256=edf473b4f5ee70a31d2410622ee605dc4a2c8c46dbc0ec53c9abbaf3960232fd

PATCHES=$HERE/patches
TC=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
CC=$TC/aarch64-linux-android$API-clang
CXX=$TC/aarch64-linux-android$API-clang++
PREFIX=$WORK/prefix
JOBS=${JOBS:-8}

[ -x "$CC" ] || { echo "build_qemu_user: no NDK clang at $CC" >&2; exit 1; }
for tool in curl meson ninja pkg-config python3 patch; do
  command -v "$tool" >/dev/null || { echo "build_qemu_user: $tool is missing" >&2; exit 1; }
done

log() { printf '\n== %s\n' "$*"; }

fetch() { # url file sha256
  local url=$1 out=$WORK/dl/$2 sha=$3
  if [ ! -f "$out" ]; then
    curl -fsSL -o "$out.part" "$url"
    mv "$out.part" "$out"
  fi
  echo "$sha  $out" | sha256sum -c --quiet -
}

apply_patches() { # dir patch...
  local dir=$1
  shift
  local p
  for p in "$@"; do
    patch -d "$dir" -p1 --forward --quiet < "$p" || { echo "patch failed: $p" >&2; exit 1; }
  done
}

replace_termux_prefix() { # dir
  # Termux's patches leave @TERMUX_PREFIX@ placeholders. Point them at
  # Android's own paths; temporary files honour $TMPDIR first.
  grep -rl '@TERMUX_PREFIX@' "$1" | xargs -r sed -i \
    -e 's#@TERMUX_PREFIX@/bin#/system/bin#g' \
    -e 's#@TERMUX_PREFIX@/tmp#/data/local/tmp#g' \
    -e 's#@TERMUX_PREFIX@#/system#g'
}

mkdir -p "$WORK/dl" "$WORK/src" "$WORK/lib" "$WORK/out"

log "sources"
fetch "https://download.qemu.org/qemu-$QEMU_VERSION.tar.xz" "qemu-$QEMU_VERSION.tar.xz" "$QEMU_SHA256"
fetch "https://download.gnome.org/sources/glib/${GLIB_VERSION%.*}/glib-$GLIB_VERSION.tar.xz" \
  "glib-$GLIB_VERSION.tar.xz" "$GLIB_SHA256"

cat > "$WORK/android-aarch64.cross" <<EOF
[binaries]
c = '$CC'
cpp = '$CXX'
ar = '$TC/llvm-ar'
ranlib = '$TC/llvm-ranlib'
strip = '$TC/llvm-strip'
nm = '$TC/llvm-nm'
pkg-config = 'pkg-config'

[properties]
pkg_config_libdir = '$PREFIX/lib/pkgconfig'
needs_exe_wrapper = true

[host_machine]
system = 'android'
cpu_family = 'aarch64'
cpu = 'aarch64'
endian = 'little'
EOF

log "glib $GLIB_VERSION (static)"
GLIB_SRC=$WORK/src/glib-$GLIB_VERSION
rm -rf "$GLIB_SRC" "$PREFIX"
tar xf "$WORK/dl/glib-$GLIB_VERSION.tar.xz" -C "$WORK/src"
apply_patches "$GLIB_SRC" "$PATCHES"/termux/glib/*.patch "$PATCHES"/orca-mobile/glib/*.patch
replace_termux_prefix "$GLIB_SRC"
meson setup "$GLIB_SRC/build-android" "$GLIB_SRC" \
  --cross-file "$WORK/android-aarch64.cross" --prefix="$PREFIX" --libdir=lib \
  --buildtype=release -Ddefault_library=static -Dtests=false \
  -Dintrospection=disabled -Dnls=disabled -Dlibmount=disabled -Dselinux=disabled \
  -Dxattr=false -Dman-pages=disabled -Ddocumentation=false -Dsysprof=disabled \
  -Dlibelf=disabled -Dglib_debug=disabled -Dc_args=-D__BIONIC__=1 >/dev/null
meson install -C "$GLIB_SRC/build-android" --quiet

log "Termux's aarch64 setjmp, and an empty librt"
# Bionic's longjmp aborts when QEMU jumps out of its signal handlers; Termux
# links its own setjmp/longjmp instead (termux-packages issue 12261).
SJ=$WORK/setjmp
rm -rf "$SJ"
mkdir -p "$SJ/private"
cp "$PATCHES/termux/setjmp-aarch64/setjmp.S" "$SJ/"
for h in "$PATCHES"/termux/setjmp-aarch64/private-*.h; do
  f=$(basename "$h")
  cp "$h" "$SJ/private/${f#private-}"
done
(cd "$SJ" && "$CC" -I. -c setjmp.S -o setjmp.o)
rm -f "$WORK/lib/libandroid-setjmp.a" "$WORK/lib/librt.a"
"$TC/llvm-ar" cr "$WORK/lib/libandroid-setjmp.a" "$SJ/setjmp.o"
# QEMU requires librt when shm_open is missing; Termux's patch supplies
# shm_open, and Android has no librt.
"$TC/llvm-ar" cr "$WORK/lib/librt.a"

cat > "$WORK/pkg-config-static" <<EOF
#!/bin/sh
PKG_CONFIG_LIBDIR=$PREFIX/lib/pkgconfig exec pkg-config --static "\$@"
EOF
chmod +x "$WORK/pkg-config-static"

log "qemu $QEMU_VERSION, x86_64-linux-user"
QEMU_SRC=$WORK/src/qemu-$QEMU_VERSION
rm -rf "$QEMU_SRC"
tar xf "$WORK/dl/qemu-$QEMU_VERSION.tar.xz" -C "$WORK/src"
apply_patches "$QEMU_SRC" "$PATCHES"/termux/qemu/*.patch "$PATCHES"/orca-mobile/qemu/*.patch
replace_termux_prefix "$QEMU_SRC"
mkdir -p "$QEMU_SRC/build-android"
(
  cd "$QEMU_SRC/build-android"
  PKG_CONFIG="$WORK/pkg-config-static" AR="$TC/llvm-ar" NM="$TC/llvm-nm" \
  RANLIB="$TC/llvm-ranlib" STRIP="$TC/llvm-strip" OBJCOPY="$TC/llvm-objcopy" \
  ../configure \
    --cross-prefix=aarch64-linux-android- --cc="$CC" --cxx="$CXX" --objcc="$CC" \
    --host-cc=gcc --target-list=x86_64-linux-user --without-default-features \
    --disable-docs --disable-werror --enable-trace-backends=nop \
    --extra-ldflags="-L$WORK/lib -l:libandroid-setjmp.a" >/dev/null
  ninja -j"$JOBS" qemu-x86_64
)

cp "$QEMU_SRC/build-android/qemu-x86_64" "$WORK/out/qemu-x86_64.debug"
"$TC/llvm-strip" -o "$WORK/out/qemu-x86_64" "$WORK/out/qemu-x86_64.debug"

log "result"
ls -l "$WORK/out"
"$TC/llvm-readelf" -d "$WORK/out/qemu-x86_64" | grep NEEDED
sha256sum "$WORK/out/qemu-x86_64"
