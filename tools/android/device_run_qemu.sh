#!/system/bin/sh
# Starts an x86-64 program under qemu-x86_64 with the dev sysroot, on an
# Android device (gate G2, through `adb shell -T`).
# usage: device_run_qemu.sh /path/to/x86_64-program [args...]
#
# Layout under $ORCA_G2_DIR (default /data/local/tmp/orca-g2):
#   qemu-x86_64   NDK build (tools/android/build_qemu_user.sh)
#   sysroot/      tools/android/make_dev_sysroot.sh output
#   tmp/ home/    created here; qemu writes its /proc emulation files to $TMPDIR

D=${ORCA_G2_DIR:-/data/local/tmp/orca-g2}
export TMPDIR="$D/tmp" HOME="$D/home"
mkdir -p "$TMPDIR" "$HOME"
exec "$D/qemu-x86_64" -L "$D/sysroot" "$@"
