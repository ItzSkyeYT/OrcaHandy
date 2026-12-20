#!/bin/bash
# Renders the light layers of the app's 3D AMS and writes app/src/main/assets/ams/*.webp. About an hour on a GTX 1650
# (DEVICE=OPTIX) and 1 GB of memory, in its own memory box. Renders already in layers/ are kept: run it again to go on
# after a stop, delete layers/ after changing scene.py. Needs Blender 5 and python3 with numpy and Pillow.
set -uo pipefail
cd "$(dirname "$0")"; out=$(cd ../../app/src/main/assets && pwd)/ams; mkdir -p layers
box=(systemd-run --user --scope -q -p MemoryMax=1800M -p MemorySwapMax=0)
lid=CROP=120,166,794,430 ext=CROP=1066,176,1252,614 tubes=CROP=444,602,1172,764
layer() { # NAME VAR=value...
  local n=$1; shift; [ -s "layers/$n.exr" ] && return; local e=(); for v in "$@"; do e+=(--setenv="$v"); done
  "${box[@]}" --setenv=SS=2 --setenv=DENOISE=0 --setenv=DEVICE="${DEVICE:-OPTIX}" --setenv=SAMPLES="${SAMPLES:-400}" "${e[@]}" \
    blender -b --factory-startup -noaudio -P scene.py -- "$PWD/layers/part-$n.exr" > "layers/$n.log" 2>&1
  [ -s "layers/part-$n.exr" ] && mv "layers/part-$n.exr" "layers/$n.exr" && echo "$(date +%H:%M) $n" || { echo "$n FAILED, see layers/$n.log"; exit 1; }
}
same() { echo "SPOOLS=$1,$1,$1,$1 EXT=$2"; }
black=000000 white=E7E7E7
SAMPLES=576 layer E $(same absent $black) LOADED=none
for grams in 1000 30 100 200 300 400 500 600 700 800 900; do
  for part in lid ext; do
    layer "K$grams@$part" $(same $black $black) GRAMS=$grams,$grams,$grams,$grams,$grams LOADED=none "${!part}"
    layer "W$grams@$part" $(same $white $white) GRAMS=$grams,$grams,$grams,$grams,$grams LOADED=none "${!part}"
  done
done
SAMPLES=576 layer Kl@tubes $(same $black $black) LOADED=all "$tubes"
SAMPLES=576 layer Wl@tubes $(same $white $white) LOADED=all "$tubes"
for part in lid ext; do
  layer "B@$part" $(same bare bare) LOADED=none "${!part}"
  SAMPLES=256 layer "R@$part" $(same $black $black) LOADED=none LIGHT=0 CAVITY=0 DARK=1 RIMGLOW=1 "${!part}"
done
"${box[@]}" blender -b --factory-startup -noaudio -P layers.py -- E {K,W}{1000,30,100,200,300,400,500,600,700,800,900} Kl Wl B R | grep npy
python3 assets.py "$out"
