#!/usr/bin/env bash
# Checks a build of the slicing engine (native/slicer) on this PC with the P2S 0.4 presets from the
# app's assets:
#   1. version 1: a generated 20 mm cube, centred by the engine, one filament; the result line and
#      the .gcode.3mf.
#   2. version 2: two cubes placed by their transforms (one turned 45 degrees),
#      two filaments, the second cube on filament 2 with its own infill, the prime tower's place,
#      preview.bin.
#   3. version 2 refusals: an object off the plate, a setting an object can't have.
#   4. preview.bin's arcs: a cylinder with arc fitting on.
#
#   tools/slicer/test_engine.sh ENGINE [qemu]
#
# ENGINE: native/slicer/build_linux_x64.sh's output. With "qemu" it runs under qemu-x86_64, as on
# phones. Each slice runs in a 1.5 GB memory box. Exit 0 when every check passes.
set -euo pipefail
ENGINE=$(readlink -f "${1:?usage: test_engine.sh ENGINE [qemu]}")
MODE=${2:-native}
REPO=$(cd "$(dirname "$0")/../.." && pwd)
P=$REPO/app/src/main/assets/slicer/profiles
W=$(mktemp -d)
trap 'rm -rf "$W"' EXIT

python3 -I - "$W" <<'EOF'
import math, struct, sys
def write_stl(path, vertices, faces):
    with open(path, "wb") as f:
        f.write(b"\0" * 80 + struct.pack("<I", len(faces)))
        for a, b, c in faces:
            f.write(struct.pack("<3f", 0, 0, 0))
            for i in (a, b, c):
                f.write(struct.pack("<3f", *vertices[i]))
            f.write(b"\0\0")
# A 20 mm cube from (0, 0, 0): 12 triangles.
v = [(x, y, z) for x in (0, 20) for y in (0, 20) for z in (0, 20)]
faces = [(0,2,1),(1,2,3),(4,5,6),(5,7,6),(0,1,4),(1,5,4),(2,6,3),(3,6,7),(0,4,2),(2,4,6),(1,3,5),(3,7,5)]
write_stl(sys.argv[1] + "/cube.stl", v, faces)
# A cylinder, 30 mm across and 4 mm tall, centred on (0, 0): its walls are curves, for arc fitting.
n = 128
v = [(15 * math.cos(2 * math.pi * i / n), 15 * math.sin(2 * math.pi * i / n), z) for z in (0, 4) for i in range(n)] + [(0, 0, 0), (0, 0, 4)]
faces = []
for i in range(n):
    j = (i + 1) % n
    faces += [(i, j, n + j), (i, n + j, n + i), (2 * n, j, i), (2 * n + 1, n + i, n + j)]
write_stl(sys.argv[1] + "/cylinder.stl", v, faces)
EOF

mkdir -p "$W/res" "$W/out" "$W/out2" "$W/out3" "$W/out4"
FAILED=0
# run_engine NAME: slices $W/NAME.json into $W/NAME.stdout; the engine's exit code goes to $W/NAME.exit.
run_engine() {
    local run=("$ENGINE" "$W/$1.json") code=0
    [ "$MODE" = qemu ] && run=(qemu-x86_64 "${run[@]}")
    systemd-run --user --scope -q -p MemoryMax=1500M env GLIBC_TUNABLES=glibc.pthread.rseq=0 "${run[@]}" > "$W/$1.stdout" || code=$?
    echo "$code" > "$W/$1.exit"
}

# --- 1. Version 1 -------------------------------------------------------------------------------
cat > "$W/v1.json" <<EOF
{"resources_dir":"$W/res","work_dir":"$W/work",
 "machine":"$P/machine/Bambu Lab P2S 0.4 nozzle.json","process":"$P/process/0.20mm Standard @BBL P2S.json",
 "filament":"$P/filament/Bambu PLA Basic @BBL P2S.json","model":"$W/cube.stl","model_name":"Cube",
 "bed_type":"Textured PEI Plate","filament_colour":"#00AE42","filament_bambu_id":"GFA00","overrides":{"sparse_infill_density":"20%","wall_loops":"3"},
 "output_gcode":"$W/out/plate_1.gcode","output_3mf":"$W/out/Cube.gcode.3mf"}
EOF
start=$(date +%s.%N)
run_engine v1
end=$(date +%s.%N)

python3 -I - "$W" "$(python3 -c "print($end - $start)")" "$MODE" <<'EOF' || FAILED=1
import json, sys, zipfile
w, seconds, mode = sys.argv[1], float(sys.argv[2]), sys.argv[3]
lines = [json.loads(l) for l in open(f"{w}/v1.stdout") if l.startswith("{")]
done = lines[-1]
fails = []
def check(ok, what):
    print(("ok   " if ok else "FAIL ") + what)
    if not ok: fails.append(what)
print("version 1: one cube, centred by the engine")
check(open(f"{w}/v1.exit").read().strip() == "0", "the engine exited with 0")
check(done.get("event") == "done" and done.get("ok") is True, f"slice finished: {done.get('error', '')}")
check(any(l.get("event") == "progress" for l in lines), "progress lines came first")
check(done.get("layers") == 100, f"100 layers of 0.2 mm (got {done.get('layers')})")
check(2 < done.get("weight_g", 0) < 8, f"a plausible weight (got {done.get('weight_g', 0):.2f} g)")
# The engine before version 2 (11 Dec 2026) gave 4.38 g and 1217 s for this request.
check(round(done.get("weight_g", 0), 2) == 4.38, f"the same weight as before version 2: 4.38 g (got {done.get('weight_g', 0):.4f} g)")
check(done.get("print_seconds") == 1217, f"the same print time as before version 2: 1217 s (got {done.get('print_seconds')})")
check("preview" in done and done["preview"] is None, "no preview asked for, none written")
used = done.get("filaments_used", [])
check(len(used) == 1 and used[0].get("index") == 0 and abs(used[0].get("weight_g", 0) - done.get("weight_g", 0)) < 1e-6,
      f"filaments_used: filament 0 with the whole weight (got {used})")
check(done.get("bed_type") == "Textured PEI Plate", "the plate asked for")
gcode = open(done["gcode"]).read()
check("; printer_model = Bambu Lab P2S" in gcode, "G-code for the P2S")
check("; sparse_infill_density = 20%" in gcode, "infill override applied")
check("; wall_loops = 3" in gcode, "walls override applied")
check("; curr_bed_type = Textured PEI Plate" in gcode, "plate in the G-code")
with zipfile.ZipFile(done["gcode_3mf"]) as z:
    names = set(z.namelist())
    check({"Metadata/plate_1.gcode", "Metadata/slice_info.config", "Metadata/project_settings.config",
           "Metadata/model_settings.config", "Metadata/plate_1.json", "3D/3dmodel.model"} <= names, "the .gcode.3mf's parts")
    info = z.read("Metadata/slice_info.config").decode()
    check('key="prediction"' in info and 'type="PLA"' in info and "#00AE42" in info.upper(), "slice info with the filament and its colour")
    check('tray_info_idx="GFA00"' in info, "Bambu's filament id for the AMS mapping")
print(f"{mode}: {seconds:.1f} s, {len(fails)} failed")
sys.exit(1 if fails else 0)
EOF

# --- 2. Version 2 -------------------------------------------------------------------------------
# Cube 1 at (60, 60). Cube 2 turned 45 degrees about Z around its own centre, which goes to
# (150, 100): T(150, 100, 0) · Rz(45°) · T(-10, -10, 0), column major.
TRANSFORMS=$(python3 -I -c '
import math, json
c = s = math.sqrt(0.5)
t1 = [1,0,0,0, 0,1,0,0, 0,0,1,0, 60,60,0,1]
tx = 150 - (c * 10 - s * 10); ty = 100 - (s * 10 + c * 10)
t2 = [c,s,0,0, -s,c,0,0, 0,0,1,0, tx,ty,0,1]
print(json.dumps(t1, separators=(",", ":")) + "|" + json.dumps(t2, separators=(",", ":")))')
T1=${TRANSFORMS%|*}
T2=${TRANSFORMS#*|}
cat > "$W/v2.json" <<EOF
{"resources_dir":"$W/res","work_dir":"$W/work2",
 "machine":"$P/machine/Bambu Lab P2S 0.4 nozzle.json","process":"$P/process/0.20mm Standard @BBL P2S.json",
 "bed_type":"Textured PEI Plate",
 "objects":[
  {"model":"$W/cube.stl","name":"Green cube","transform":$T1,"extruder":1},
  {"model":"$W/cube.stl","name":"Red cube","transform":$T2,"extruder":2,"overrides":{"sparse_infill_density":"40%"}}],
 "filaments":[
  {"preset":"filament/Bambu PLA Basic @BBL P2S.json","colour":"#00AE42","bambu_id":"GFA00"},
  {"preset":"$P/filament/Generic PLA @BBL P2S.json","colour":"#FF0000","bambu_id":"GFL99"}],
 "wipe_tower":{"x":180.0,"y":180.0},
 "output_gcode":"$W/out2/plate_1.gcode","output_3mf":"$W/out2/Cubes.gcode.3mf","output_preview":"$W/out2/preview.bin"}
EOF
start=$(date +%s.%N)
run_engine v2
end=$(date +%s.%N)

python3 -I - "$W" "$(python3 -c "print($end - $start)")" "$MODE" <<'EOF' || FAILED=1
import json, math, os, re, struct, sys, zipfile
w, seconds, mode = sys.argv[1], float(sys.argv[2]), sys.argv[3]
lines = [json.loads(l) for l in open(f"{w}/v2.stdout") if l.startswith("{")]
done = lines[-1]
fails = []
def check(ok, what):
    print(("ok   " if ok else "FAIL ") + what)
    if not ok: fails.append(what)
print("version 2: two placed cubes, two filaments, prime tower, preview.bin")
check(open(f"{w}/v2.exit").read().strip() == "0", "the engine exited with 0")
check(done.get("event") == "done" and done.get("ok") is True, f"slice finished: {done.get('error', '')}")
if fails:
    print(f"{mode}: {seconds:.1f} s, {len(fails)} failed"); sys.exit(1)
check(done.get("layers") == 100, f"100 layers of 0.2 mm (got {done.get('layers')})")
used = {u["index"]: u for u in done.get("filaments_used", [])}
check(set(used) == {0, 1} and all(u["weight_g"] > 1 and u["length_mm"] > 300 for u in used.values()),
      f"filaments_used: both filaments, each with a cube's worth (got {done.get('filaments_used')})")
check(abs(sum(u["weight_g"] for u in used.values()) - done["weight_g"]) < 1e-6, "the filaments' weights add up to the total")

gcode = open(done["gcode"]).read()
check(re.search(r"^M620 S1A", gcode, re.M) is not None and re.search(r"^T1\b", gcode, re.M) is not None, "the G-code changes to filament 2 (M620 S1A, T1)")
check("; filament_colour = #00AE42;#FF0000" in gcode, "both colours in the G-code's settings")
check("; wipe_tower_x = 180" in gcode and "; wipe_tower_y = 180" in gcode, "the prime tower where it was asked for")
check(re.search(r"^; flush_volumes_matrix = 0,\d+(\.\d+)?,\d+(\.\d+)?,0$", gcode, re.M) is not None, "a 2 × 2 flushing matrix")

with zipfile.ZipFile(done["gcode_3mf"]) as z:
    info = z.read("Metadata/slice_info.config").decode()
    settings = z.read("Metadata/model_settings.config").decode()
    names3mf = z.namelist()
filaments = {f.group(1): f.group(0) for f in re.finditer(r'<filament id="(\d+)"[^>]*/>', info)}
check(set(filaments) == {"1", "2"}, f"slice info lists two filaments (got {sorted(filaments)})")
f1, f2 = filaments.get("1", ""), filaments.get("2", "")
check('tray_info_idx="GFA00"' in f1 and 'type="PLA"' in f1 and 'color="#00AE42"' in f1.upper().replace("COLOR=", "color="), f"filament 1: PLA, #00AE42, GFA00 ({f1})")
check('tray_info_idx="GFL99"' in f2 and 'type="PLA"' in f2 and 'color="#FF0000"' in f2.upper().replace("COLOR=", "color="), f"filament 2: PLA, #FF0000, GFL99 ({f2})")
check(all(float(re.search(r'used_g="([0-9.]+)"', f).group(1)) > 1 for f in (f1, f2) if f), "each filament's grams in the slice info")
# Since 13 Dec the .gcode.3mf leaves the models out, as OrcaSlicer's GUI writes sliced files (SkipModel):
# model_settings.config then has the plate but no objects, so the red cube's spool shows in the G-code.
check(re.search(r"^M620 S1A$", gcode, re.M) is not None and re.search(r"^T1$", gcode, re.M) is not None, "the G-code changes to filament 2 for the red cube")
check(not any(n.startswith("3D/Objects/") for n in names3mf), "no model meshes in the .gcode.3mf (as OrcaSlicer's GUI)")

# preview.bin
path = done.get("preview")
check(path is not None and os.path.exists(path), "preview.bin written")
data = open(path, "rb").read()
magic, version, move_count, layer_count, extruders = struct.unpack_from("<4sIIII", data, 0)
check(magic == b"OHPV" and version == 1, "preview.bin's header")
check(len(data) == 32 + 12 * layer_count + 32 * move_count, f"preview.bin's size matches its counts ({move_count} moves, {layer_count} layers)")
check(extruders == 2, f"two extruders in preview.bin (got {extruders})")
check(abs(layer_count - 100) <= 1, f"about 100 layers in preview.bin (got {layer_count})")
layers = [struct.unpack_from("<fII", data, 32 + 12 * i) for i in range(layer_count)]
check(all(layers[i][1] == (layers[i - 1][1] + layers[i - 1][2] if i else 0) for i in range(layer_count)) and sum(l[2] for l in layers) == move_count,
      "the layers cover the moves one after the other")
check(abs(layers[0][0] - 0.2) < 0.01 and abs(layers[-1][0] - 20.0) < 0.21, f"layers from 0.2 to 20 mm (got {layers[0][0]:.2f} to {layers[-1][0]:.2f})")
base = 32 + 12 * layer_count
moves = [struct.unpack_from("<BBBB7f", data, base + 32 * i) for i in range(move_count)]
roles = {m[1] for m in moves if m[0] == 10}
check({1, 2} <= roles, f"inner and outer walls (roles 1 and 2) present (roles: {sorted(roles)})")
check(13 in roles, "the prime tower (role 13) present")
tower = [m for m in moves if m[0] == 10 and m[1] == 13]
check(bool(tower) and 176 < min(m[4] for m in tower) < 181 and 176 < min(m[5] for m in tower) < 181,
      "the prime tower's front left corner at (180, 180), less its 3 mm brim")
check(all(m[1] == 0 for m in moves if m[0] != 10), "role 0 for everything that isn't an extrusion")
check(all(m[2] < 2 for m in moves), "every move on filament 0 or 1")
prints = [m for m in moves if m[0] == 10 and m[1] not in (14,)]
check(all(-0.01 <= m[4] <= 256.01 and -0.01 <= m[5] <= 256.01 and 0 < m[6] <= 20.01 for m in prints), "every extrusion inside the plate and under 20 mm")
check(all(m[7] > 0 and m[8] > 0 for m in prints), "extrusions have a width and a height")
times = [m[10] for m in moves]
check(all(b >= a for a, b in zip(times, times[1:])) and 0 < times[-1] <= done["print_seconds"] * 1.05,
      f"times only go forward, to about the print time ({times[-1]:.0f} s of {done['print_seconds']} s)")
# Which cube each extrusion belongs to: cube 1 spans 60..80 × 60..80; cube 2's corners are 14.2 mm
# from (150, 100).
def cube(m):
    x, y = m[4], m[5]
    if 59 <= x <= 81 and 59 <= y <= 81: return 1
    if abs(x - 150) + abs(y - 100) <= 14.3: return 2
    return 0
on_cube = {1: set(), 2: set()}
infill = {1: 0.0, 2: 0.0}
prev = None
for m in moves:
    c = cube(m) if m[0] == 10 else 0
    if c and m[1] != 13:
        on_cube[c].add(m[2])
        if m[1] == 4 and prev is not None:
            infill[c] += math.hypot(m[4] - prev[4], m[5] - prev[5])
    prev = m
check(on_cube[1] == {0} and on_cube[2] == {1}, f"cube 1 printed with filament 0, cube 2 with filament 1 (got {on_cube})")
check(infill[2] > 1.5 * infill[1] > 0, f"cube 2's own 40% infill: more sparse infill than cube 1's 15% ({infill[2]:.0f} mm against {infill[1]:.0f} mm)")
corners = [(m[4], m[5]) for m in moves if m[0] == 10 and m[1] == 2 and cube(m) == 2]
check(any(abs(x - 150) < 1 and abs(y - 100) > 13 for x, y in corners) and any(abs(y - 100) < 1 and abs(x - 150) > 13 for x, y in corners),
      "cube 2 turned 45 degrees: its outer wall reaches its corners on the axes through its centre")
print(f"{mode}: {seconds:.1f} s, {len(fails)} failed")
sys.exit(1 if fails else 0)
EOF

# --- 3. Version 2 refusals ----------------------------------------------------------------------
cat > "$W/floating.json" <<EOF
{"resources_dir":"$W/res","work_dir":"$W/work3",
 "machine":"$P/machine/Bambu Lab P2S 0.4 nozzle.json","process":"$P/process/0.20mm Standard @BBL P2S.json",
 "filament":"$P/filament/Bambu PLA Basic @BBL P2S.json",
 "objects":[{"model":"$W/cube.stl","name":"Floating","transform":[1,0,0,0, 0,1,0,0, 0,0,1,0, 60,60,5,1]}],
 "output_gcode":"$W/out3/plate_1.gcode"}
EOF
cat > "$W/badkey.json" <<EOF
{"resources_dir":"$W/res","work_dir":"$W/work3",
 "machine":"$P/machine/Bambu Lab P2S 0.4 nozzle.json","process":"$P/process/0.20mm Standard @BBL P2S.json",
 "filament":"$P/filament/Bambu PLA Basic @BBL P2S.json",
 "objects":[{"model":"$W/cube.stl","name":"Cube","transform":[1,0,0,0, 0,1,0,0, 0,0,1,0, 60,60,0,1],"overrides":{"nozzle_diameter":"0.6"}}],
 "output_gcode":"$W/out3/plate_1.gcode"}
EOF
cat > "$W/outside.json" <<EOF
{"resources_dir":"$W/res","work_dir":"$W/work3",
 "machine":"$P/machine/Bambu Lab P2S 0.4 nozzle.json","process":"$P/process/0.20mm Standard @BBL P2S.json",
 "filament":"$P/filament/Bambu PLA Basic @BBL P2S.json",
 "objects":[{"model":"$W/cube.stl","name":"Cube","transform":[1,0,0,0, 0,1,0,0, 0,0,1,0, 250,60,0,1]}],
 "output_gcode":"$W/out3/plate_1.gcode"}
EOF
for name in floating badkey outside; do run_engine $name; done

python3 -I - "$W" <<'EOF' || FAILED=1
import json, sys
w = sys.argv[1]
fails = []
def check(ok, what):
    print(("ok   " if ok else "FAIL ") + what)
    if not ok: fails.append(what)
def done(name):
    lines = [json.loads(l) for l in open(f"{w}/{name}.stdout") if l.startswith("{")]
    return lines[-1] if lines else {}, open(f"{w}/{name}.exit").read().strip()
print("version 2: refusals")
d, code = done("floating")
check(code == "1" and d.get("ok") is False and d.get("stage") == "validate" and "resting on the plate" in d.get("error", "") and "5.00" in d.get("error", ""),
      f"an object 5 mm above the plate is refused ({d.get('error')})")
d, code = done("badkey")
check(code == "1" and d.get("ok") is False and "nozzle_diameter" in d.get("error", ""), f"a printer setting on an object is refused, naming it ({d.get('error')})")
d, code = done("outside")
check(code == "1" and d.get("ok") is False and "outside the printable area" in d.get("error", ""), f"an object over the plate's edge is refused ({d.get('error')})")
print(f"{len(fails)} failed")
sys.exit(1 if fails else 0)
EOF

# --- 4. Arcs in preview.bin ---------------------------------------------------------------------
cat > "$W/arcs.json" <<EOF
{"resources_dir":"$W/res","work_dir":"$W/work4",
 "machine":"$P/machine/Bambu Lab P2S 0.4 nozzle.json","process":"$P/process/0.20mm Standard @BBL P2S.json",
 "filaments":[{"preset":"filament/Bambu PLA Basic @BBL P2S.json","colour":"#00AE42","bambu_id":"GFA00"}],
 "objects":[{"model":"$W/cylinder.stl","name":"Disc","transform":[1,0,0,0, 0,1,0,0, 0,0,1,0, 128,128,0,1]}],
 "overrides":{"enable_arc_fitting":"1"},
 "output_gcode":"$W/out4/plate_1.gcode","output_preview":"$W/out4/preview.bin"}
EOF
run_engine arcs

python3 -I - "$W" <<'EOF' || FAILED=1
import json, math, re, struct, sys
w = sys.argv[1]
fails = []
def check(ok, what):
    print(("ok   " if ok else "FAIL ") + what)
    if not ok: fails.append(what)
print("version 2: arcs in preview.bin (one filament in `filaments`, arc fitting on)")
lines = [json.loads(l) for l in open(f"{w}/arcs.stdout") if l.startswith("{")]
done = lines[-1]
check(done.get("ok") is True, f"slice finished: {done.get('error', '')}")
if fails:
    sys.exit(1)
gcode = open(done["gcode"]).read()
arcs = len(re.findall(r"^G[23] ", gcode, re.M))
check(arcs > 0, f"the G-code has arcs ({arcs} G2/G3 lines)")
data = open(done["preview"], "rb").read()
_, _, count, layers, _ = struct.unpack_from("<4sIIII", data, 0)
base = 32 + 12 * layers
moves = [struct.unpack_from("<BBBB7f", data, base + 32 * i) for i in range(count)]
starts = sum(1 for m in moves if m[3] & 1)
check(0 < starts <= arcs, f"arc starts marked in preview.bin ({starts}, at most one per G2/G3 line)")
walls = [m for m in moves if m[0] == 10 and m[1] == 2 and abs(m[6] - 2.0) < 0.05]
radius = [math.hypot(m[4] - 128, m[5] - 128) for m in walls]
check(len(walls) > 64 and all(14.4 < r < 15.1 for r in radius), f"the outer wall's points lie on the circle ({len(walls)} at z = 2 mm, radius {min(radius):.2f} to {max(radius):.2f} mm)")
print(f"{len(fails)} failed")
sys.exit(1 if fails else 0)
EOF

[ "$FAILED" = 0 ] && echo "all checks passed" || { echo "SOME CHECKS FAILED"; exit 1; }
