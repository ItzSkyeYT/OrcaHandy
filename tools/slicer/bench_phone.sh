#!/usr/bin/env bash
# Times the slicing engine on a phone over adb, the way the app runs it, without installing anything:
# the engine (and QEMU for an x86-64 engine), the app's presets and a model go to
# /data/local/tmp/ohbench, each case is sliced RUNS times, and everything is removed after.
#
#   tools/slicer/bench_phone.sh SERIAL ENGINE MODEL.stl [RUNS] [QEMU]
#
# ENGINE: liborcahandy_slicer.so from a slicer stage (x86-64: runs under QEMU, give QEMU =
#         libqemu_x86_64.so from the emulator stage; arm64: runs directly).
# Cases ("Speed"): "benchy" = the model at 100 % on the plate's centre, 0.20 mm
# Standard, like a first slice in the app; "big" = the model at 200 % with supports on (tree(auto),
# the preset's type), a slow case. Both write the G-code, the .gcode.3mf and preview.bin.
# Prints one line per run: case, seconds, and when each of the engine's stages began (seconds). Exit 0 when every run finished with "done".
set -euo pipefail
SERIAL=${1:?usage: bench_phone.sh SERIAL ENGINE MODEL.stl [RUNS] [QEMU]}
ENGINE=$(readlink -f "${2:?engine}")
MODEL=$(readlink -f "${3:?model}")
RUNS=${4:-2}
QEMU=${5:-}
REPO=$(cd "$(dirname "$0")/../.." && pwd)
ADB=${ADB:-$HOME/Android/Sdk/platform-tools/adb}
D=/data/local/tmp/ohbench
L=$(mktemp -d)
trap 'rm -rf "$L"; "$ADB" -s "$SERIAL" shell rm -rf "$D" >/dev/null 2>&1 || true' EXIT
a() { "$ADB" -s "$SERIAL" "$@"; }

kind=$(file -b "$ENGINE")
case "$kind" in
  *x86-64*) [ -n "$QEMU" ] || { echo "bench_phone: an x86-64 engine needs QEMU (5th argument)" >&2; exit 64; }
            RUN="$D/libqemu_x86_64.so $D/liborcahandy_slicer.so" ;;
  *aarch64*|*ARM\ aarch64*) RUN="$D/liborcahandy_slicer.so" ;;
  *) echo "bench_phone: $ENGINE is neither x86-64 nor arm64: $kind" >&2; exit 64 ;;
esac

python3 -I - "$MODEL" "$D" "$L" <<'EOF'
import json, struct, sys
model, d, out = sys.argv[1:4]
with open(model, "rb") as f:
    f.seek(80); n = struct.unpack("<I", f.read(4))[0]
    lo = [1e9] * 3; hi = [-1e9] * 3
    for _ in range(n):
        rec = f.read(50)
        for v in range(3):
            p = struct.unpack_from("<3f", rec, 12 + 12 * v)
            for i in range(3):
                lo[i] = min(lo[i], p[i]); hi[i] = max(hi[i], p[i])
P = f"{d}/profiles"
def request(case, scale, overrides):
    # Column-major: scale about the model's own box, its centre to the plate's centre (128, 128), on the bed.
    cx, cy = (lo[0] + hi[0]) / 2, (lo[1] + hi[1]) / 2
    t = [scale, 0, 0, 0, 0, scale, 0, 0, 0, 0, scale, 0, 128 - scale * cx, 128 - scale * cy, -scale * lo[2], 1]
    w = f"{d}/{case}"
    return {
        "resources_dir": f"{d}/res", "work_dir": f"{w}/work",
        "machine": f"{P}/machine/Bambu Lab P2S 0.4 nozzle.json", "process": f"{P}/process/0.20mm Standard @BBL P2S.json",
        "filament": f"{P}/filament/Bambu PLA Basic @BBL P2S.json", "model_name": "Bench",
        "bed_type": "Textured PEI Plate", "overrides": overrides,
        "objects": [{"model": f"{d}/model.stl", "name": "Bench", "transform": t, "extruder": 1, "overrides": {}}],
        "filaments": [{"preset": f"{P}/filament/Bambu PLA Basic @BBL P2S.json", "colour": "#00AE42", "bambu_id": "GFA00"}],
        "output_gcode": f"{w}/plate_1.gcode", "output_3mf": f"{w}/Bench.gcode.3mf", "output_preview": f"{w}/preview.bin",
    }
for case, scale, ov in (("benchy", 1.0, {}), ("big", 2.0, {"enable_support": "1"})):
    json.dump(request(case, scale, ov), open(f"{out}/{case}.json", "w"))
EOF

cat > "$L/run.sh" <<EOF
# run.sh CASE: one slice; every stdout line prefixed with the phone's clock in nanoseconds (the PC subtracts:
# the phone's shell only does 32-bit arithmetic).
cd $D/\$1 || exit 1
rm -rf work plate_1.gcode Bench.gcode.3mf preview.bin
export GLIBC_TUNABLES=glibc.pthread.rseq=0 TMPDIR=$D/tmp HOME=$D/\$1 LANG=C.UTF-8
echo "\$(date +%s%N) start"
# Only stage changes get a time: a date per line (240 "layer N" lines) slowed the reading enough to delay
# the native engine's end by about 2 s.
$RUN $D/\$1.json 2>$D/\$1/stderr.log | while IFS= read -r l; do
  case "\$l" in *'G-code: layer'*) echo "0 \$l" ;; *) echo "\$(date +%s%N) \$l" ;; esac
done
echo "\$(date +%s%N) end"
EOF

a shell "rm -rf $D && mkdir -p $D/tmp $D/res $D/benchy $D/big"
a push -q "$ENGINE" "$D/liborcahandy_slicer.so" >/dev/null
[ -n "$QEMU" ] && a push -q "$QEMU" "$D/libqemu_x86_64.so" >/dev/null
a push -q "$REPO/app/src/main/assets/slicer/profiles" "$D/" >/dev/null
[ -d "$REPO/app/src/main/assets/slicer/resources" ] && a push -q "$REPO/app/src/main/assets/slicer/resources/." "$D/res/" >/dev/null
a push -q "$MODEL" "$D/model.stl" >/dev/null
a push -q "$L/benchy.json" "$L/big.json" "$L/run.sh" "$D/" >/dev/null
a shell "chmod 755 $D/*.so"

fail=0
for case in benchy big; do
  for i in $(seq 1 "$RUNS"); do
    a shell "sh $D/run.sh $case" > "$L/$case-$i.log" || true
    python3 -I - "$L/$case-$i.log" "$case" "$i" <<'EOF' || fail=1
import json, sys
path, case, run = sys.argv[1:4]
stages, done, start, end, last = [], None, None, None, None
for line in open(path):
    ns, _, rest = line.rstrip("\n").partition(" ")
    if ns == "0": continue  # a "layer N" line, not timed
    t = int(ns) / 1e9
    if rest == "start": start = t; continue
    if rest == "end": end = t; continue
    try: ev = json.loads(rest)
    except ValueError: continue
    if ev.get("event") == "progress":
        # One entry per stage: "Generating G-code: layer N" lines count as one stage.
        text = ev["text"].split(": layer")[0]
        if text != last: stages.append(f"{text} {t - start:.1f}"); last = text
    elif ev.get("event") in ("done", "failed"): done = ev
ok = bool(done and done.get("event") == "done" and done.get("ok", True))
summary = f"{done.get('layers')} layers, {done.get('weight_g', 0):.2f} g, {done.get('print_seconds')} s print" if ok else f"FAILED {done}"
print(f"{case} #{run}: {end - start:.1f} s  ({summary})")
print("   " + " | ".join(stages))
sys.exit(0 if ok else 1)
EOF
  done
done
[ "$fail" = 0 ] || { echo "bench_phone: a run failed; stderr of the last one:" >&2; a shell "tail -5 $D/big/stderr.log $D/benchy/stderr.log" >&2 || true; }
exit "$fail"
