# Notice

OrcaHandy, an Android app for Bambu Lab 3D printers.
Copyright (C) 2026 Skye and the OrcaHandy contributors.

This program is free software: you can redistribute it and/or modify it under
the terms of the GNU General Public License as published by the Free Software
Foundation, version 3 of the License (see [`LICENSE`](LICENSE)). It is
distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
without even the implied warranty of MERCHANTABILITY or FITNESS FOR A
PARTICULAR PURPOSE.

## Additional term (GPL-3.0, section 7(b))

As permitted by section 7(b) of the GNU General Public License version 3, the
following author attribution must be preserved:

> Any modified version of OrcaHandy that you convey (for example a fork),
> and any work based on it, must keep a visible credit to OrcaHandy and its
> author Skye, with a link to https://github.com/ItzSkyeYT/OrcaHandy, in its
> README or equivalent main documentation, and in any "About" or credits
> screen it has.

A one-line "Based on OrcaHandy by Skye" with the link is enough.

## Not part of this program

OrcaHandy does not include, bundle or redistribute Bambu Lab's network
plugin. When a user signs in with Bambu Lab, the app downloads the plugin from
Bambu's own servers onto that user's phone and runs it unmodified. The plugin
is Bambu Lab's software under Bambu Lab's terms. OrcaHandy is not affiliated
with or endorsed by Bambu Lab; "Bambu Lab" and "Bambu Handy" are their names.

Icons include path data from Material Icons (Apache License 2.0).

## What a release's APK carries

Besides OrcaHandy's own code, an APK from the Releases page has these parts. The
app shows their licence texts: Help and about, "What it's built with"
(`app/src/main/assets/licences`).

| Part | What it is | Licence |
| --- | --- | --- |
| `liborcahandy_slicer.so` | OrcaSlicer 2.5.3's slicing engine (tag `v2.5.3`) with `native/slicer/android/orcaslicer-2.5.3-android-engine.patch`. Its libraries, with their versions, addresses and checksums, are in `native/slicer/android/build_deps.sh` | AGPL-3.0; each library its own |
| `libengine_malloc.so` | oneTBB 2021.5's allocator | Apache-2.0 |
| `libqemu_x86_64.so` | QEMU 11.1.4, with GLib 2.90.2, PCRE2 10.46, libffi 3.5.2 and proxy-libintl 0.5, and the patches in `tools/android/patches/` (Termux's, and two of OrcaHandy's) | GPL-2.0; GLib and proxy-libintl LGPL; PCRE2 BSD; libffi MIT |
| `guest.zip`, `sysroot/` | Ubuntu 24.04's own packages, unmodified: glibc 2.39, GCC 14.2's libstdc++ and libgcc, zlib 1.3, the CA certificates. `sysroot/MANIFEST.txt` has the exact versions | LGPL-2.1 or later; GPL-3.0 with GCC's runtime exception; Zlib; MPL-2.0 |
| `guest.zip`, `plugin-host` | This repository's `native/plugin-host` | GPL-3.0, as OrcaHandy |
| `guest.zip`, `cert/` | OrcaSlicer's `resources/cert` | AGPL-3.0 |
| App libraries | AndroidX, Compose, Kotlin and its coroutines, OkHttp, ZXing; WebRTC in Stream's build | Apache-2.0; WebRTC BSD-3-Clause |
| Google ML Kit | Text recognition, for reading a spool's label on the phone | Google's ML Kit terms; not free software |

The sources of QEMU, GLib and its parts, glibc, GCC's libraries and zlib, exactly
as used, are attached to each release beside the APK.

The empty-spool weights by brand (`core/.../stats/SpoolBrands.kt`) come from
SpoolmanDB (https://github.com/Donkie/SpoolmanDB), MIT License, Copyright (c)
2024 Donkie.

Spool NFC tags are read in the OpenPrintTag format (https://github.com/prusa3d/OpenPrintTag,
MIT License, Copyright 2025 Prusa Research a.s.); its sample tag is used as a test
fixture (`core/src/test/resources/spooltags/`). The OpenSpool format is
https://github.com/RobThree/OpenSpool.

How Bambu Lab's own spool tags are laid out, and how the keys that open them for reading are made from the tag's id,
was worked out by the Bambu Research Group (https://github.com/Bambu-Research-Group/RFID-Tag-Guide); their example
roll is a test fixture (`BambuTagTest`, `BambuTagKeysTest`). OrcaHandy only reads these tags.

## The slicer's engine and presets (AGPL-3.0)

Builds made with the slicer bundle (`-Porcahandy.slicerDir`, built by `tools/slicer/stage_slicer.sh`)
carry OrcaSlicer's slicing engine, `libslic3r`, as `liborcahandy_slicer.so`,
and the Bambu Lab printer, process and filament presets from OrcaSlicer's
`resources/profiles/BBL` (flattened, in `app/src/main/assets/slicer/profiles`).
Both are OrcaSlicer's (https://github.com/OrcaSlicer/OrcaSlicer), which builds
on Bambu Studio, PrusaSlicer and Slic3r, under the GNU Affero General Public
License version 3. The engine's driver, `native/slicer/`, is under the AGPL-3.0
too; its preset handling follows OrcaMicro (github.com/whoxllm/OrcaMicro,
AGPL-3.0).

The P2S's toolhead under the AMS (`app/src/main/res/drawable-nodpi/toolhead_p2s.png`) is OrcaSlicer's own render,
trimmed (its `resources/images/fd_calibration_auto_n7.png`), under the AGPL-3.0 as well.

OrcaHandy's own code stays under the GPL-3.0 with the attribution term above.
The two are combined as section 13 of both licences allows: each part keeps its
licence, and the AGPL's terms apply to the engine and presets in the combined
app. Anyone who receives an APK with the engine can get its complete source:
this repository, the OrcaSlicer version it is built from (named with each
release), and the scripts that build it (`native/slicer/`, `tools/slicer/`).

