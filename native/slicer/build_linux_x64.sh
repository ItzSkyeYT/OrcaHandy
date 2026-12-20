#!/bin/bash
# Builds orcahandy-slicer for x86-64 Linux as one static binary, against an OrcaSlicer tree that
# has already been built (its libslic3r and deps). That binary runs inside the app's QEMU guest:
# a stepping stone, until the native Android engine replaces it.
#
#   build_linux_x64.sh <OUT_DIR> <ORCA_TREE>
#
# ORCA_TREE: an OrcaSlicer 2.5.3 checkout already built Release with SLIC3R_STATIC
# (build_linux.sh -dsr). It is only read.
# Runs at the lowest priority, so the build machine's other work comes first.
set -euo pipefail
OUT=${1:?usage: build_linux_x64.sh OUT_DIR ORCA_TREE}
ORCA=${2:?usage: build_linux_x64.sh OUT_DIR ORCA_TREE}
HERE=$(cd "$(dirname "$0")" && pwd)
B=$ORCA/build
DEP=$ORCA/deps/build/OrcaSlicer_dep/usr/local
mkdir -p "$OUT"

[ -f "$B/src/libslic3r/Release/liblibslic3r.a" ] || { echo "no Release libslic3r in $B" >&2; exit 1; }

# The defines libslic3r itself was compiled with (build/CMakeFiles/impl-Release.ninja), so the
# headers mean the same thing on both sides.
DEFINES="-DBBL_RELEASE_TO_PUBLIC=1 -DBOOST_ATOMIC_NO_LIB -DBOOST_ATOMIC_STATIC_LINK -DBOOST_CHRONO_NO_LIB
 -DBOOST_CHRONO_STATIC_LINK -DBOOST_CONTAINER_NO_LIB -DBOOST_CONTAINER_STATIC_LINK -DBOOST_DATE_TIME_NO_LIB
 -DBOOST_DATE_TIME_STATIC_LINK -DBOOST_FILESYSTEM_NO_LIB -DBOOST_FILESYSTEM_STATIC_LINK=1 -DBOOST_IOSTREAMS_NO_LIB
 -DBOOST_IOSTREAMS_STATIC_LINK -DBOOST_LOCALE_NO_LIB -DBOOST_LOCALE_STATIC_LINK -DBOOST_LOG_NO_LIB -DBOOST_LOG_STATIC_LINK
 -DBOOST_NOWIDE_NO_LIB -DBOOST_PROGRAM_OPTIONS_NO_LIB -DBOOST_PROGRAM_OPTIONS_STATIC_LINK -DBOOST_RANDOM_NO_LIB
 -DBOOST_RANDOM_STATIC_LINK -DBOOST_SERIALIZATION_NO_LIB -DBOOST_SERIALIZATION_STATIC_LINK -DBOOST_THREAD_NO_LIB
 -DBOOST_THREAD_STATIC_LINK -DBOOST_THREAD_USE_LIB -DCGAL_LINKED_WITH_TBB -DLIBNEST2D_GEOMETRIES_libslic3r
 -DLIBNEST2D_OPTIMIZER_nlopt -DLIBNEST2D_STATIC -DLIBNEST2D_THREADING_tbb -DNDEBUG -DOCC_CONVERT_SIGNALS
 -DOPENVDB_OPENEXR_STATICLIB -DOPENVDB_STATICLIB -DSLIC3R_CAD -DTBB_USE_CAPTURED_EXCEPTION=0 -DUNICODE -DUSE_TBB -D_UNICODE
 -DOPENVDB_ABI_VERSION_NUMBER=8"
INCLUDES="-I$ORCA/src/libslic3r -I$B/src/libslic3r -I$ORCA/deps_src/clipper2/Clipper2Lib/include -isystem $ORCA/src
 -isystem $B/src/dev-utils/platform -isystem $ORCA/src/libigl -isystem $DEP/include -isystem $DEP/include/occt
 -isystem $DEP/include/eigen3 -isystem $ORCA/deps_src/admesh -isystem $ORCA/deps_src -isystem $ORCA/deps_src/libigl
 -isystem $ORCA/deps_src/libnest2d/include -isystem $ORCA/deps_src/miniz -isystem $DEP/include/opencv4
 -isystem $ORCA/deps_src/glu-libtess/include -isystem $ORCA/deps_src/semver -isystem $DEP/include/OpenEXR"

echo "compiling orcahandy_slicer.cpp"
nice -n 19 g++ -std=gnu++17 -O2 -fext-numeric-literals -fsigned-char -w $DEFINES $INCLUDES \
    -c "$HERE/orcahandy_slicer.cpp" -o "$OUT/orcahandy_slicer.o"
nice -n 19 gcc -x c++ -O2 -w -isystem $ORCA/deps_src -c "$HERE/nanosvg.cpp" -o "$OUT/nanosvg.o"

OCCT=$(ls "$DEP"/lib/occt/libTK*.a | tr '\n' ' ')
BOOST=$(ls "$DEP"/lib/libboost_*.a | grep -v -e wserialization -e cobalt -e type_erasure -e url -e json -e graph -e timer | tr '\n' ' ')
LIBS="$B/src/libslic3r/Release/liblibslic3r.a $B/src/libslic3r/Release/liblibslic3r_cgal.a
 $B/deps_src/libnest2d/Release/liblibnest2d.a $B/deps_src/miniz/Release/libminiz_static.a
 $B/deps_src/clipper2/Release/libClipper2.a $B/deps_src/glu-libtess/Release/libglu-libtess.a
 $B/deps_src/admesh/Release/libadmesh.a $B/deps_src/mcut/Release/libmcut.a $B/deps_src/qoi/Release/libqoi.a
 $B/lib/Release/libsemver.a $B/deps_src/minilzo/Release/libminilzo_static.a
 $DEP/lib/libopencv_world.a $DEP/lib/libassimp.a $OCCT $DEP/lib/libdraco.a $DEP/lib/libjpeg.a $BOOST
 $DEP/lib/libgmpxx.a $DEP/lib/libmpfr.a $DEP/lib/libgmp.a $DEP/lib/libpng.a $DEP/lib/libqhullcpp.a
 $DEP/lib/libqhullstatic_r.a $DEP/lib/libtbbmalloc.a $DEP/lib/libtbb.a $DEP/lib/libopenvdb.a $DEP/lib/libHalf-2_5.a
 $DEP/lib/libblosc.a $DEP/lib/libslvs.a $DEP/lib/libnlopt.a $DEP/lib/liblibnoise_static.a $DEP/lib/libexpat.a
 $DEP/lib/libzlibstatic.a $DEP/lib/libcrypto.a"

# glibc's start_thread registers each new thread's robust futex list (set_robust_list) while every
# signal is still blocked. Android's app sandbox refuses that call, and with SIGSYS blocked the kernel
# kills the process (seen on the emulator). Robust lists are of no use here (Android refuses them to
# every app), so this build links its own copy of pthread_create.o with that one call made a no-op.
mkdir -p "$OUT/glibc"
(cd "$OUT/glibc" && ar x /usr/lib/x86_64-linux-gnu/libc.a pthread_create.o)
python3 -I - "$OUT/glibc/pthread_create.o" <<'PY'
import sys
path = sys.argv[1]
data = bytearray(open(path, "rb").read())
# mov $0x18,%esi; lea 0x2e0(%rax),%rdi; mov $0x111,%eax (set_robust_list); syscall
call = bytes.fromhex("be18000000488db8e0020000b8110100000f05")
if data.count(call) != 1:
    sys.exit(f"pthread_create.o: expected start_thread's set_robust_list call once, found {data.count(call)}")
at = data.index(call) + len(call) - 2
data[at:at + 2] = bytes.fromhex("6690")  # syscall -> 2-byte nop
open(path, "wb").write(data)
print("pthread_create.o: start_thread no longer calls set_robust_list")
PY

echo "linking (static)"
# -e orcahandy_entry: the SIGSYS guard goes in before glibc starts; --wrap keeps SIGSYS unblocked in
# TBB's workers (see orcahandy_slicer.cpp).
nice -n 19 g++ -static -O2 -Wl,-e,orcahandy_entry -Wl,--wrap=pthread_sigmask -Wl,--wrap=sigprocmask -o "$OUT/orcahandy-slicer" "$OUT/orcahandy_slicer.o" "$OUT/nanosvg.o" "$OUT/glibc/pthread_create.o" \
    -Wl,--start-group $LIBS -Wl,--end-group -llzma -lz -lpthread -ldl -lm -lrt 2> "$OUT/link.log" || { tail -40 "$OUT/link.log"; exit 1; }
grep -v -e "statically linked applications requires at runtime" -e "in function" "$OUT/link.log" | tail -5 || true
cp "$OUT/orcahandy-slicer" "$OUT/orcahandy-slicer.debug"
strip "$OUT/orcahandy-slicer"
ls -la "$OUT/orcahandy-slicer" "$OUT/orcahandy-slicer.debug"
file "$OUT/orcahandy-slicer"
