#!/usr/bin/env python3
"""Flatten OrcaSlicer's Bambu Lab system profiles for the phone's slicer.

OrcaSlicer's profiles chain through `inherits` and pull G-code templates in with `include`.
The phone's engine (native/slicer/orcahandy_slicer.cpp) takes standalone presets, so this
resolves both the way PresetBundle::load_vendor_configs_from_json does: the parent's resolved
keys, then each included preset's own keys in the order listed, then the preset's own keys.

    flatten_profiles.py <OrcaSlicer resources/profiles dir> <out dir> [machine name ...] [--source=label]

Default machine: "Bambu Lab P2S 0.4 nozzle". For each machine it writes
machine/<name>.json, every process and filament preset that lists the machine in
`compatible_printers`, and index.json (names, defaults, filament types and colours) for the app.
Only facts from the profiles are copied; nothing is invented.
"""
import json
import sys
from pathlib import Path

VENDOR = "BBL"
# Keys that describe a file in the chain rather than a setting.
CHAIN_KEYS = {"inherits", "include", "instantiation", "name", "type", "from", "setting_id",
              "filament_id", "description", "renamed_from", "version"}


def load_vendor(profiles: Path):
    index = json.loads((profiles / f"{VENDOR}.json").read_text())
    presets = {}
    for kind_key, kind in (("machine_model_list", "machine_model"), ("machine_list", "machine"),
                           ("process_list", "process"), ("filament_list", "filament")):
        for entry in index.get(kind_key, []):
            path = profiles / VENDOR / entry["sub_path"]
            data = json.loads(path.read_text())
            name = data.get("name") or entry["name"]
            presets[(kind, name)] = data
    return index, presets


def resolve(presets, kind, name, cache, trail=()):
    key = (kind, name)
    if key in cache:
        return cache[key]
    if key not in presets:
        raise KeyError(f"{kind} preset not found: {name}")
    if key in trail:
        raise ValueError(f"inherits loop: {' -> '.join(n for _, n in trail)} -> {name}")
    data = presets[key]
    parent = data.get("inherits")
    merged = dict(resolve(presets, kind, parent, cache, trail + (key,))) if parent else {}
    includes = data.get("include", [])
    if isinstance(includes, str):
        includes = [includes]
    for included in includes:
        if (kind, included) not in presets:
            raise KeyError(f"{name}: include not found: {included}")
        merged.update({k: v for k, v in presets[(kind, included)].items() if k not in CHAIN_KEYS})
    merged.update({k: v for k, v in data.items() if k not in CHAIN_KEYS})
    # Identity keys come from the preset itself; filament_id and setting_id fall back to the parent's.
    for k in ("name", "type", "from", "instantiation"):
        if k in data:
            merged[k] = data[k]
    merged["name"] = name
    merged["type"] = kind
    for k in ("filament_id", "setting_id"):
        if k in data:
            merged[k] = data[k]
        elif parent:
            inherited = resolve(presets, kind, parent, cache).get(k)
            if inherited:
                merged[k] = inherited
    cache[key] = merged
    return merged


def compatible(preset: dict, machine: str) -> bool:
    printers = preset.get("compatible_printers") or []
    return machine in printers


def file_name(name: str) -> str:
    return "".join(c if c.isalnum() or c in " .-_@()" else "_" for c in name) + ".json"


def main():
    if len(sys.argv) < 3:
        print(__doc__)
        sys.exit(2)
    args = [a for a in sys.argv[1:] if not a.startswith("--source=")]
    source = next((a.split("=", 1)[1] for a in sys.argv[1:] if a.startswith("--source=")), "")
    profiles, out = Path(args[0]), Path(args[1])
    machines = args[2:] or ["Bambu Lab P2S 0.4 nozzle"]
    index, presets = load_vendor(profiles)
    # OrcaSlicer 2.5 gives Bambu filaments ids of its own ("OF…"); the AMS and Bambu's print files use
    # Bambu's ("GFA00"). OrcaSlicer's map between them (resources/printers/bambu_filament_ids.json).
    ids_file = profiles.parent / "printers" / "bambu_filament_ids.json"
    bambu_ids = {k: v.get("bambu_id", "") for k, v in json.loads(ids_file.read_text())["filaments"].items()} if ids_file.is_file() else {}
    cache = {}
    listing = {"vendor": VENDOR, "profile_version": index.get("version"), "source": source, "machines": []}
    for machine_name in machines:
        machine = resolve(presets, "machine", machine_name, cache)
        if machine.get("instantiation") != "true":
            raise ValueError(f"{machine_name} is not a printable machine preset")
        (out / "machine").mkdir(parents=True, exist_ok=True)
        (out / "machine" / file_name(machine_name)).write_text(json.dumps(machine, indent=1, ensure_ascii=False))

        processes, filaments = [], []
        for (kind, name), data in sorted(presets.items()):
            if kind not in ("process", "filament") or data.get("instantiation") != "true":
                continue
            resolved = resolve(presets, kind, name, cache)
            if not compatible(resolved, machine_name):
                continue
            (out / kind).mkdir(parents=True, exist_ok=True)
            (out / kind / file_name(name)).write_text(json.dumps(resolved, indent=1, ensure_ascii=False))
            if kind == "process":
                processes.append({"name": name, "file": f"process/{file_name(name)}",
                                  "layer_height": resolved.get("layer_height")})
            else:
                filaments.append({"name": name, "file": f"filament/{file_name(name)}",
                                  "filament_id": resolved.get("filament_id", ""),
                                  "bambu_id": bambu_ids.get(resolved.get("filament_id", ""), ""),
                                  "type": (resolved.get("filament_type") or [""])[0],
                                  "vendor": (resolved.get("filament_vendor") or [""])[0],
                                  "colour": (resolved.get("default_filament_colour") or [""])[0]})
        listing["machines"].append({
            "name": machine_name,
            "file": f"machine/{file_name(machine_name)}",
            "printer_model": machine.get("printer_model"),
            "nozzle_diameter": (machine.get("nozzle_diameter") or [""])[0],
            "printable_area": machine.get("printable_area"),
            "printable_height": machine.get("printable_height"),
            "default_process": machine.get("default_print_profile"),
            "default_filament": (machine.get("default_filament_profile") or [""])[0],
            "processes": sorted(processes, key=lambda p: (float(p["layer_height"] or 0), p["name"])),
            "filaments": sorted(filaments, key=lambda f: (f["vendor"] != "Bambu Lab", f["type"], f["name"])),
        })
    (out / "index.json").write_text(json.dumps(listing, indent=1, ensure_ascii=False))
    m = listing["machines"][0]
    print(f"{m['name']}: {len(m['processes'])} processes, {len(m['filaments'])} filaments -> {out}")


if __name__ == "__main__":
    main()
