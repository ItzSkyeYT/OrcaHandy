# The 3D AMS

The AMS on the printer page, the AMS page and the print setup is a Blender render, coloured on the phone.

- `scene.py` builds everything: our own model of the AMS 2 Pro (from its outside measurements and Bambu's store photo;
  no CAD in it), the spools, the tubes, the light and the camera.
- `render.sh` renders the light layers and writes `app/src/main/assets/ams/*.webp` (about 3 MB in all). It keeps what
  is already in `layers/`, so it can be stopped and run again.
- `export.py` writes the same scene as a glTF file instead of a render (`DEVICE=NONE TO_METRES=0.001 blender -b
  --factory-startup -noaudio -P export.py -- ams-2-pro.glb`): the AMS 2 Pro, its spools and tubes, about 2 MB, in metres, the
  lid and glass as glTF transmission. For anyone who wants the model; it isn't used by the app.
- `layers.py` and `assets.py` are its two last steps. `assets.mix()` adds the layers up as the app does, to look at
  colours on a PC.

**Why layers:** a lit spool is what it looks like in black, plus its colour times the light a white one sends back. So
the scene is rendered with no spools (`empty`), with black ones (`black`) and with white ones (`light` = white less
black), the tubes with black and white filament (`tubes`, and `light` again), the rims of a picked spool lit on
their own (`glow`), and rolls without filament (`bare`, for one the printer doesn't recognise). `AmsPicture` (core) adds them up in linear light for any colour a slot can have. Checked on
13 Dec 2026 against a render of the same colours: each part's mean colour within 1 of 255 (the fed tube within 3).

One thing isn't physical: behind the smoky lid, pale filaments are drawn lighter than rendered (`lift`), because white
read as grey and yellow as olive.

**Levels:** the rolls are rendered with 30, 100, 200 ... 900 g on them besides a full 1000 g (`GRAMS`), as `level-*`: only
the parts that change, black filament and the light of white, side by side (`AmsPicture.Level`).

A full spool's filament stops 25 mm short of its 200 mm rim: measured on a photo of a real AMS.
