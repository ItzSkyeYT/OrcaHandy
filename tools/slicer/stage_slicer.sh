#!/usr/bin/env bash
# Stages the slicing engine for the app build.
#
# usage: stage_slicer.sh OUT_DIR ENGINE_X64 [ENGINE_ARM64]
#   OUT_DIR       empty folder outside the repository; pass it to Gradle as -Porcahandy.slicerDir=OUT_DIR
#   ENGINE_X64    native/slicer/build_linux_x64.sh's output (orcahandy-slicer, static x86-64), or "-" for
#                 a phone-only release: x86-64 devices then have no slicer (phones never run it)
#   ENGINE_ARM64  native/slicer/android/build_engine.sh's output (orcahandy-slicer-arm64, Android arm64)
#
# Produces OUT_DIR/jniLibs/{x86_64,arm64-v8a}/liborcahandy_slicer.so and OUT_DIR/engine.version.
# x86-64 devices (the test emulator) run the x86-64 engine as it is. arm64 phones run ENGINE_ARM64
# natively; without it they get the x86-64 engine and run it under QEMU (the stepping stone, so a
# phone build then needs -Porcahandy.emulatorDir as well, which every phone build has anyway).
set -euo pipefail
if [ $# -lt 2 ] || [ $# -gt 3 ]; then sed -n '2,13p' "$0" >&2; exit 64; fi
OUT=$1 X64=$2 ARM64=${3:-}
if [ -e "$OUT" ] && [ -n "$(ls -A "$OUT" 2>/dev/null)" ]; then echo "stage_slicer: $OUT is not empty" >&2; exit 1; fi
if [ "$X64" = - ]; then
  [ -n "$ARM64" ] || { echo "stage_slicer: without the x86-64 engine, the arm64 one is needed" >&2; exit 1; }
else
  file "$X64" | grep -q "x86-64.*statically linked" || { echo "stage_slicer: $X64 is not a static x86-64 program" >&2; exit 1; }
fi
if [ -n "$ARM64" ]; then
  file "$ARM64" | grep -q "ELF 64-bit.*ARM aarch64" || { echo "stage_slicer: $ARM64 is not an arm64 program" >&2; exit 1; }
fi
mkdir -p "$OUT/jniLibs/x86_64" "$OUT/jniLibs/arm64-v8a"
[ "$X64" = - ] || cp "$X64" "$OUT/jniLibs/x86_64/liborcahandy_slicer.so"
if [ -n "$ARM64" ]; then
  cp "$ARM64" "$OUT/jniLibs/arm64-v8a/liborcahandy_slicer.so"
  chmod 755 "$OUT/jniLibs/arm64-v8a/liborcahandy_slicer.so"
  # Its memory allocator, which build_engine.sh leaves next to it: the app loads it ahead of Android's.
  m=$(dirname "$ARM64")/libengine_malloc.so
  if [ -f "$m" ]; then install -m 755 "$m" "$OUT/jniLibs/arm64-v8a/libengine_malloc.so"; else echo "stage_slicer: no libengine_malloc.so next to the arm64 engine: it will slice about a sixth slower" >&2; fi
else
  ln "$OUT/jniLibs/x86_64/liborcahandy_slicer.so" "$OUT/jniLibs/arm64-v8a/liborcahandy_slicer.so" 2>/dev/null \
    || cp "$X64" "$OUT/jniLibs/arm64-v8a/liborcahandy_slicer.so"
fi
{ [ "$X64" = - ] || sha256sum "$X64" | cut -d' ' -f1; [ -z "$ARM64" ] || sha256sum "$ARM64" | cut -d' ' -f1; } > "$OUT/engine.version"
ls -l "$OUT/jniLibs"/*
