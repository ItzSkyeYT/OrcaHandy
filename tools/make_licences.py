#!/usr/bin/env python3
"""Writes the licence texts the app shows (Help and about, Licences) into app/src/main/assets/licences.

usage: make_licences.py DOWNLOADS QEMU_SOURCE GUEST_LICENCES MLKIT_AAR...

  DOWNLOADS       native/slicer/android/build_deps.sh's downloads folder (the engine's libraries)
  QEMU_SOURCE     tools/android/build_qemu_user.sh's src folder (QEMU, and GLib with its subprojects)
  GUEST_LICENCES  tools/android/make_guest.sh's licences folder (Ubuntu's copyright files)
  MLKIT_AAR...    Google's libraries (com.google.mlkit, play-services): their own lists of parts

The long licences come from the SPDX texts in /usr/share/licenses/spdx. Run it again when a part changes;
NOTICE.md names every part with its version.
"""
import json
import re
import sys
import tarfile
import zipfile
from pathlib import Path

OUT = Path(__file__).resolve().parent.parent / "app/src/main/assets/licences"
SPDX = Path("/usr/share/licenses/spdx")
LONG = {"GPL-3.0": "GPL-3.0-only", "AGPL-3.0": "AGPL-3.0-only", "GPL-2.0": "GPL-2.0-only", "LGPL-2.1": "LGPL-2.1-only",
        "LGPL-3.0": "LGPL-3.0-only", "Apache-2.0": "Apache-2.0", "MPL-2.0": "MPL-2.0"}

WEBRTC = """Copyright (c) 2011, The WebRTC project authors. All rights reserved.

Redistribution and use in source and binary forms, with or without modification, are permitted provided that the
following conditions are met:

  * Redistributions of source code must retain the above copyright notice, this list of conditions and the following
    disclaimer.

  * Redistributions in binary form must reproduce the above copyright notice, this list of conditions and the
    following disclaimer in the documentation and/or other materials provided with the distribution.

  * Neither the name of Google nor the names of its contributors may be used to endorse or promote products derived
    from this software without specific prior written permission.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES,
INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL,
SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR
SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY,
WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF
THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE."""

MIT = """Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated
documentation files (the "Software"), to deal in the Software without restriction, including without limitation the
rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit
persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the
Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE
WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR
COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR
OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE."""


def from_archive(folder: Path, name: str, member: str) -> str:
    """The file whose path ends in /member inside the archive whose name starts with name."""
    path = next(p for p in sorted(folder.iterdir()) if p.name.startswith(name))
    if path.suffix == ".zip":
        with zipfile.ZipFile(path) as z:
            hit = next(n for n in z.namelist() if n.count("/") == 1 and n.endswith("/" + member))
            return z.read(hit).decode("utf-8", "replace")
    with tarfile.open(path) as t:
        hit = next(n for n in t.getnames() if n.lstrip("./").count("/") == 1 and n.endswith("/" + member))
        return t.extractfile(hit).read().decode("utf-8", "replace")


def google_parts(aars: list[Path]) -> dict[str, list[str]]:
    """Each different licence text in Google's lists, with the parts that carry it."""
    texts: dict[str, set[str]] = {}
    # The Apache License's own words are in Apache-2.0.txt: here only once named, each part's own lines stay.
    apache = re.compile(r"[ \t]*Apache License\s+Version 2\.0, January 2004.*?END OF TERMS AND CONDITIONS", re.S)
    for aar in aars:
        with zipfile.ZipFile(aar) as z:
            if "third_party_licenses.json" not in z.namelist():
                continue
            blob = z.read("third_party_licenses.txt")
            for name, at in json.loads(z.read("third_party_licenses.json")).items():
                text = blob[at["start"]:at["start"] + at["length"]].decode("utf-8", "replace").strip()
                text = apache.sub("Apache License, Version 2.0 (Apache-2.0.txt)", text).strip()
                texts.setdefault(text, set()).add(name)
    return {t: sorted(names, key=str.lower) for t, names in texts.items()}


def main() -> None:
    if len(sys.argv) < 5:
        sys.exit(__doc__)
    downloads, qemu, guest = (Path(a) for a in sys.argv[1:4])
    OUT.mkdir(parents=True, exist_ok=True)
    for name, spdx in LONG.items():
        (OUT / f"{name}.txt").write_text((SPDX / f"{spdx}.txt").read_text().strip() + "\n")

    glib = next((qemu).glob("glib-*"))
    sub = glib / "subprojects"
    gcc = (guest / "libgcc-s1.txt").read_text()
    exception = re.search(r"GCC RUNTIME LIBRARY EXCEPTION\n.*?unaffected by the copyleft\s+requirements of the license of GCC\.", gcc, re.S)
    parts = [
        ("Boost, in the slicer's engine", from_archive(downloads, "boost-", "LICENSE_1_0.txt")),
        ("cereal, in the slicer's engine", from_archive(downloads, "cereal-", "LICENSE")),
        ("Expat, in the slicer's engine", from_archive(downloads, "expat-", "COPYING")),
        ("libjpeg-turbo, in the slicer's engine", from_archive(downloads, "jpeg-", "LICENSE.md")),
        ("libpng, in the slicer's engine", from_archive(downloads, "png-", "LICENSE")),
        ("NLopt, in the slicer's engine", from_archive(downloads, "nlopt-", "COPYING")),
        ("Open CASCADE, in the slicer's engine: LGPL-2.1 with this exception", from_archive(downloads, "occt-", "OCCT_LGPL_EXCEPTION.txt")),
        ("OpenCV, in the slicer's engine: Apache-2.0", from_archive(downloads, "opencv-", "COPYRIGHT")),
        ("QEMU, the emulator", (next(qemu.glob("qemu-*")) / "LICENSE").read_text()),
        ("PCRE2, in the emulator", (next(sub.glob("pcre2-*")) / "LICENCE.md").read_text()),
        ("libffi, in the emulator", (next(sub.glob("libffi-*")) / "LICENSE").read_text()),
        ("GCC's libraries (libstdc++, libgcc), run by the emulator: GPL-3.0 with this exception",
         exception.group(0) if exception else sys.exit("make_licences: no runtime exception in Ubuntu's GCC notice")),
        ("The GNU C library, run by the emulator: Ubuntu's notice", (guest / "libc6.txt").read_text()),
        ("zlib, run by the emulator: Ubuntu's notice", (guest / "zlib1g.txt").read_text()),
        ("WebRTC (Stream's Android build, itself Apache-2.0)", WEBRTC),
        ("SpoolmanDB's empty spool weights", "Copyright (c) 2024 Donkie\n\n" + MIT),
        ("OpenPrintTag", "Copyright 2025 Prusa Research a.s.\n\n" + MIT),
    ]
    rule = "\n\n" + "-" * 60 + "\n\n"
    (OUT / "others.txt").write_text(rule.join(f"{title}\n\n{text.strip()}" for title, text in parts) + "\n")

    google = google_parts([Path(a) for a in sys.argv[4:]])
    ordered = sorted(google.items(), key=lambda kv: kv[1][0].lower())
    (OUT / "ml-kit.txt").write_text(rule.join(f"{', '.join(names)}\n\n{text}" for text, names in ordered) + "\n")
    for f in sorted(OUT.iterdir()):
        print(f"{f.stat().st_size:8d}  {f.name}")


if __name__ == "__main__":
    main()
