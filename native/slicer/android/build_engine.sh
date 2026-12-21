#!/usr/bin/env bash
# SPDX-License-Identifier: AGPL-3.0-or-later
# Builds the native arm64 engine ("The native engine"): OrcaSlicer's libslic3r with
# orcaslicer-2.5.3-android-engine.patch, plus ../orcahandy_slicer.cpp as an Android program, against
# the libraries from build_deps.sh. Writes OUT/orcahandy-slicer-arm64 (stripped) for
# tools/slicer/stage_slicer.sh.
#
#   native/slicer/android/build_engine.sh ORCA_TREE OUT_DIR
#
# ORCA_TREE: a copy of the OrcaSlicer source that this script may patch (the patch goes in once).
# Environment: as build_deps.sh (ANDROID_NDK_ROOT, OH_WORK, OH_JOBS); OH_ENGINE_BUILD (the build folder) and
# OH_CFLAGS (extra compiler flags) are optional.
# Where memory is short, run it in a memory box: systemd-run --user --scope -p MemoryMax=6G nice -n 19 …
set -euo pipefail
ORCA=$(readlink -f "${1:?usage: build_engine.sh ORCA_TREE OUT_DIR}")
OUT=${2:?usage: build_engine.sh ORCA_TREE OUT_DIR}
HERE=$(cd "$(dirname "$0")" && pwd)
: "${ANDROID_NDK_ROOT:?Set ANDROID_NDK_ROOT to an Android NDK}"
OH_WORK=${OH_WORK:-$HOME/.local/share/orcahandy/native-slicer}
export OH_PREFIX=$OH_WORK/prefix
JOBS=${OH_JOBS:-$(nproc)}
NDK_BIN=$ANDROID_NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin
PATCH=$HERE/orcaslicer-2.5.3-android-engine.patch
BUILD=${OH_ENGINE_BUILD:-$OH_WORK/build-engine}
die() { echo "build_engine: $*" >&2; exit 1; }
[ -f "$OH_PREFIX/.stamps/opencv" ] && [ -f "$OH_PREFIX/.stamps/occt" ] || die "libraries missing in $OH_PREFIX; run build_deps.sh first"

if patch -d "$ORCA" -p1 -R --dry-run --silent < "$PATCH" >/dev/null 2>&1; then
    echo "==> $ORCA is already patched"
else
    patch -d "$ORCA" -p1 --forward --silent < "$PATCH" || die "the patch doesn't apply to $ORCA"
fi

launcher=()
command -v ccache >/dev/null && launcher=(-DCMAKE_C_COMPILER_LAUNCHER=ccache -DCMAKE_CXX_COMPILER_LAUNCHER=ccache)
echo "==> configuring"
# Extra compiler flags, if any, go in as cache values (OH_CFLAGS): toolchain.cmake appends its own to them,
# while CFLAGS in the environment would be hidden. Tried: -ffp-contract=off didn't bring the G-code
# closer to the x86-64 engine's ("Same slice?"), so the shipped engine is built without it.
# The build folders' names stay out of the program (its log lines carry their file's path).
FLAGS="${OH_CFLAGS:-} -ffile-prefix-map=$OH_WORK=. -ffile-prefix-map=$ORCA=. -ffile-prefix-map=$HERE=. -ffile-prefix-map=$BUILD=."
cmake -S "$ORCA" -B "$BUILD" -G Ninja -DCMAKE_TOOLCHAIN_FILE="$HERE/toolchain.cmake" -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_C_FLAGS="$FLAGS" -DCMAKE_CXX_FLAGS="$FLAGS" \
    -DCMAKE_PREFIX_PATH="$OH_PREFIX" -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
    -DORCAHANDY_ENGINE=ON -DORCAHANDY_DIR="$HERE" \
    -DSLIC3R_GUI=OFF -DSLIC3R_CAD=ON -DSLIC3R_STATIC=ON -DSLIC3R_PCH=OFF -DSLIC3R_ENC_CHECK=OFF -DBUILD_TESTS=OFF \
    -DOpenCV_DIR="$OH_PREFIX/sdk/native/jni" "${launcher[@]}"

echo "==> building"
log=$BUILD/build.log
# -k 0: every compile error of the run, not just the first; the summary below picks them out.
if ! cmake --build "$BUILD" --target orcahandy_slicer -j "$JOBS" -- -k 0 2>&1 | tee "$log"; then
    grep -E "error:|FAILED:|undefined (reference|symbol)" "$log" | head -80 >&2 || true
    die "the engine did not build"
fi
engine=$(find "$BUILD" -name orcahandy-slicer -type f -perm -u+x | head -1)
[ -n "$engine" ] || die "no orcahandy-slicer in $BUILD"
mkdir -p "$OUT"
"$NDK_BIN/llvm-strip" --strip-unneeded -o "$OUT/orcahandy-slicer-arm64" "$engine"
# The allocator it runs with, TBB's behind malloc's names (engine_malloc.c).
"$NDK_BIN/aarch64-linux-android28-clang" -O2 -s -fPIC -shared -fvisibility=hidden -o "$OUT/libengine_malloc.so" "$HERE/engine_malloc.c" \
    -Wl,--whole-archive "$OH_PREFIX/lib/libtbbmalloc.a" -Wl,--no-whole-archive -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384 \
    -lc++_static -lc++abi -ldl
file "$OUT/orcahandy-slicer-arm64"
ls -l "$OUT/orcahandy-slicer-arm64"
