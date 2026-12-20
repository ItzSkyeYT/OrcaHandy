#!/usr/bin/env python3
"""A pretend Bambu Lab printer on the local network, for testing the app's LAN mode.

It speaks just enough MQTT 3.1.1 over TLS 1.2 on port 8883, like a real
printer: username `bblp` plus an access code, `device/<serial>/report` and
`device/<serial>/request`, full status reports, `pushall`, `get_version`, and
echoes for pause, resume, stop, `gcode_line` (heater targets) and the chamber light (`ledctrl`, reported in `lights_report`). With
`--developer-mode off` it reports `print.fun` bit 29 set and refuses commands
with "mqtt message verify failed", as real firmware does. It starts unhomed
(`home_flag` bits 0 to 2 clear) and homes on `back_to_center` or `G28`; moves
and the extruder are just echoed.

The certificate is generated at startup in a temporary directory (CN = the
serial) and deleted as soon as TLS has loaded it, so nothing is left behind
even if the script is killed; nothing is written to the repository. Values are
test values: never use a real access code or serial here.

From an Android emulator the host is reachable as 10.0.2.2.

While it runs, `kill -USR1 <pid>` turns Developer Mode off or on, and
`kill -USR2 <pid>` starts a new print from 0%. With `--idle` it starts idle.

It has an AMS 2 Pro with four made-up spools and an empty external spool,
reported the way a P2S reports them (`ams`, `vir_slot`, the loaded slot in
`device.extruder.info[].snow`, the settings in `cfg`), and answers Bambu
Studio's filament commands: a load or unload goes through its steps over a
few seconds, slots can be set and cleared, drying counts down. Both keep the same certificate,
so the app stays connected (restarting the script makes a new certificate,
which the app rightly treats as a different printer).

Usage:
    tools/fake_printer.py --serial 22E00FAKE000001 --access-code testcod1
"""

import argparse
import hashlib
import json
import math
import shutil
import signal
import socket
import ssl
import struct
import subprocess
import tempfile
import threading
import time
import zlib

CONNECT, CONNACK, PUBLISH, PUBACK, SUBSCRIBE, SUBACK, PINGREQ, PINGRESP, DISCONNECT = 1, 2, 3, 4, 8, 9, 12, 13, 14


def encode_length(n):
    out = bytearray()
    while True:
        digit = n % 128
        n //= 128
        out.append(digit | (0x80 if n else 0))
        if not n:
            return bytes(out)


FILES_PORT = 6000


# What the pretend models hold, as Bambu Studio writes a sliced 3MF's Metadata (made-up numbers): the
# benchy one plate of orange PLA; the clips two plates, the second needing black PETG and white PLA.
MODEL_PLATES = {
    "Fake benchy.gcode.3mf": (2, [(1, 2723, 12.3, [(1, "PLA", "#FF6A13", "GFA00", 12.3)])]),
    "Cable clips x12.gcode.3mf": (3, [(1, 1800, 6.0, [(1, "PLA", "#0A2989", "GFA00", 6.0)]),
                                      (2, 2400, 9.5, [(3, "PETG", "#000000", "GFG00", 7.5), (2, "PLA", "#FFFFFF", "GFA00", 2.0)])]),
}


def slice_info(name):
    _, plates = MODEL_PLATES[name]
    out = ['<?xml version="1.0" encoding="UTF-8"?>', "<config>"]
    for index, seconds, grams, filaments in plates:
        out += ["  <plate>", f'    <metadata key="index" value="{index}"/>', f'    <metadata key="prediction" value="{seconds}"/>',
                f'    <metadata key="weight" value="{grams}"/>']
        out += [f'    <filament id="{fid}" tray_info_idx="{idx}" type="{kind}" color="{colour}" used_g="{used}"/>'
                for fid, kind, colour, idx, used in filaments]
        out.append("  </plate>")
    out.append("</config>")
    return "\n".join(out).encode()


def project_settings(name):
    count, _ = MODEL_PLATES[name]
    return json.dumps({"filament_colour": ["#FFFFFF"] * count, "filament_type": ["PLA"] * count}).encode()


def plate_png(index):
    """A small solid PNG per plate (no imaging library): orange for plate 1, blue for others."""
    width, height = 64, 48
    r, g, b = (255, 106, 19) if index == 1 else (10, 41, 137)
    rows = b"".join(b"\0" + bytes([r, g, b]) * width for _ in range(height))
    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b""))


GCODE_FILE = None  # --gcode
PIECE_BYTES = 1024 * 1024


def plate_gcode(name, index):
    """A plate's G-code as Bambu Studio writes it (#14), made up: the plate's grams of 1.75 mm PLA at 1.24 g/cm³,
    over 240 layers, bottom-heavy (each layer a little less than the one below), relative extrusion."""
    plates = {plate: grams for plate, _, grams, _ in MODEL_PLATES[name][1]}
    if index not in plates:
        return None
    if GCODE_FILE:
        with open(GCODE_FILE, "rb") as f:  # --gcode: a real one instead, for timing
            return f.read()
    layers = 240
    total_mm = plates[index] / (math.pi * 0.875 * 0.875 / 1000.0 * 1.24)
    weights = [layers + 1 - k for k in range(1, layers + 1)]
    out = ["; HEADER_BLOCK_START", f"; total layer number: {layers}", "; filament_density: 1.24",
           "; filament_diameter: 1.75", "; filament: 1", "; HEADER_BLOCK_END", "M83"]
    for k, w in enumerate(weights, start=1):
        out += ["; CHANGE_LAYER", f"; Z_HEIGHT: {k * 0.2:.2f}", f"G1 X{k % 200} Y{k % 200} E{total_mm * w / sum(weights):.5f}"]
    return "\n".join(out).encode()


def sub_file(path):
    """A piece of a model file, as SUB_FILE asks for it ("<file path>#<inner path>"); None when missing."""
    file_path, _, inner = path.partition("#")
    name = file_path.rsplit("/", 1)[-1]
    if name not in MODEL_PLATES:
        return None
    if inner == "Metadata/slice_info.config":
        return slice_info(name)
    if inner == "Metadata/project_settings.config":
        return project_settings(name)
    if inner.startswith("Metadata/plate_") and inner.endswith(".png"):
        return plate_png(int(inner[len("Metadata/plate_"):-len(".png")]))
    if inner.startswith("Metadata/plate_") and inner.endswith(".gcode"):
        return plate_gcode(name, int(inner[len("Metadata/plate_"):-len(".gcode")]))
    return None


def serve_files(conn, printer, access_code):
    """The printer's file service on port 6000 (P2S): 16-byte little-endian frames (length, magic, sequence,
    0); a login on subchannel 1, then JSON on subchannel 2: the StartStreamEx setup and LIST_INFO for the
    models (two in internal storage, none on the USB stick). Read-only: nothing else is answered."""
    def read_exact(n):
        data = b""
        while len(data) < n:
            chunk = conn.recv(n - len(data))
            if not chunk:
                raise ConnectionError("closed")
            data += chunk
        return data

    def frame(magic, payload):
        conn.sendall(struct.pack("<IIII", len(payload), magic, 1, 0) + payload)

    try:
        while True:
            length, magic, _, _ = struct.unpack("<IIII", read_exact(16))
            payload = read_exact(length) if length else b""
            if magic == 0x0101013F:
                user, code = payload[:8].rstrip(b"\0").decode(), payload[8:16].rstrip(b"\0").decode()
                ok = user == "bblp" and code == access_code
                print(f"file service login: {'accepted' if ok else 'wrong access code'}", flush=True)
                if not ok:
                    return
                frame(0x0001013F, b"\0" * 4)
                continue
            if magic != 0x0102013F:
                continue
            request = json.loads(payload.split(b"\n\n")[0])
            if request.get("mtype") == 12291:
                frame(0x0002013F, json.dumps({"mtype": 12291, "sequence": 0, "result": 0, "reply": {}}).encode())
            elif request.get("cmdtype") == 2:
                # Pieces of a model file, one answer frame each (result 1 while more follow, 0 for the last).
                paths = request.get("req", {}).get("paths", [])
                found = [(p, sub_file(p)) for p in paths]
                found = [(p, data) for p, data in found if data is not None]
                print(f"file service: {len(found)} of {len(paths)} pieces", flush=True)
                if not found:
                    frame(0x0002013F, json.dumps({"cmdtype": 2, "mtype": 12289, "sequence": request.get("sequence"), "result": 12}).encode())
                # A big piece goes in 1 MB frames, as a printer sends it (OrcaHandy takes frames of 8 MB at most).
                frames = [(p, data[at:at + PIECE_BYTES], at, len(data))
                          for p, data in found for at in range(0, max(len(data), 1), PIECE_BYTES)]
                for i, (p, part, at, size) in enumerate(frames):
                    head = {"cmdtype": 2, "mtype": 12289, "sequence": request.get("sequence"),
                            "result": 0 if i == len(frames) - 1 else 1,
                            "reply": {"path": p, "offset": at, "size": len(part), "total": size}}
                    frame(0x0002013F, json.dumps(head).encode() + b"\n\n" + part)
            elif request.get("cmdtype") == 1:
                storage = request.get("req", {}).get("storage")
                print(f"file service: list {storage or 'usb'}", flush=True)
                files = printer.model_files() if storage == "emmc" else []
                frame(0x0002013F, json.dumps({"cmdtype": 1, "mtype": 12289, "sequence": request.get("sequence"), "result": 0,
                                              "reply": {"file_lists": files}}).encode())
            else:
                frame(0x0002013F, json.dumps({"cmdtype": request.get("cmdtype"), "mtype": 12289,
                                              "sequence": request.get("sequence"), "result": -1}).encode())
    except (ConnectionError, OSError, ssl.SSLError, ValueError):
        pass
    finally:
        conn.close()


def packet(header, body):
    return bytes([header]) + encode_length(len(body)) + body


def string(value):
    data = value.encode()
    return struct.pack("!H", len(data)) + data


class Printer:
    """The simulated machine. All mutation happens under `lock`."""

    def __init__(self, serial, developer_mode, idle=False, alerts=False, update=False):
        self.serial = serial
        self.developer_mode = developer_mode
        self.lock = threading.Lock()
        self.state = "IDLE" if idle else "RUNNING"
        self.percent = 12
        self.total_layers = 240
        self.nozzle, self.nozzle_target = 219.7, 220
        self.bed, self.bed_target = 59.8, 60
        self.error = 0
        self.homed = False
        self.clients = []
        # The AMS (made-up spools; tag ids are fake) and what is in the nozzle.
        def tray(i, kind, name, color, remain, low, high, dry):
            return {"id": str(i), "tray_type": kind, "tray_sub_brands": name, "tray_info_idx": "GFA00" if kind == "PLA" else "GFG00",
                    "tray_color": color, "cols": [color], "ctype": 2, "remain": remain, "nozzle_temp_min": str(low),
                    "nozzle_temp_max": str(high), "tag_uid": f"F0000000000001{i}0", "tray_uuid": f"FAKE{i:028d}",
                    "tray_weight": "1000", "drying_temp": str(dry), "drying_time": "8"}
        self.trays = [tray(0, "PLA", "PLA Basic", "000000FF", 100, 190, 230, 55),
                      tray(1, "PLA", "PLA Basic", "0A2989FF", 21, 190, 230, 55),
                      tray(2, "PLA", "PLA Basic", "C12E1FFF", 89, 190, 230, 55),
                      tray(3, "PETG", "PETG Basic", "000000FF", 100, 230, 260, 65)]
        self.external = {"id": "255", "tray_type": "", "tray_color": "FFFFFF00", "remain": 0, "tag_uid": "0000000000000000",
                         "nozzle_temp_min": "0", "nozzle_temp_max": "0"}
        self.snow = 0xFFFF          # loaded slot: unit << 8 | slot, 0xFFFF none
        self.change = None          # (target or None, steps left)
        self.drying = 0             # minutes left
        self.cfg = 0x489205FDA19    # read on insert, estimate remain, auto-refill
        self.exist = 0xF
        self.hms = [{"attr": 0x0C000300, "code": 0x00020013}, {"attr": 0x07002300, "code": 0x00030001}] if alerts else []  # real P2S codes (Bambu has words for them)
        self.update = update
        self.job_name = "Fake benchy"
        self.spool_use = False
        self.light = False
    def fill(self, slots, loaded):
        """--slots and --loaded: a spool per slot (RRGGBB, several joined by + for a multi-colour one), `empty` or `unset`."""
        for i, what in enumerate(slots.split(",") if slots else []):
            tray = self.external if i == 4 else self.trays[i]
            tray.update({"tag_uid": "0000000000000000", "tray_uuid": "0" * 32, "tray_sub_brands": ""})   # no Bambu tag: can be edited
            if what in ("empty", "unset"):
                tray.update({"tray_type": "", "tray_color": "00000000", "cols": [], "remain": -1})
                if what == "empty" and i < 4:
                    self.exist &= ~(1 << i)
            else:
                what, _, left = what.partition("@")
                if left:
                    tray["remain"] = int(left)
                colours = [c + "FF" for c in what.split("+")]
                tray.update({"tray_type": "PLA", "tray_info_idx": "GFL99", "tray_color": colours[0], "cols": colours,
                             "nozzle_temp_min": "190", "nozzle_temp_max": "230"})
        if loaded:
            self.snow = 0xFF00 if loaded == "ext" else int(loaded[1]) - 1

    def report(self):
        with self.lock:
            fun = 0x1B3FF9CB7 if not self.developer_mode else 0x193FF9CB7
            return {"print": {
                "command": "push_status", "msg": 0, "sequence_id": "2021",
                "gcode_state": self.state, "subtask_name": self.job_name, "gcode_file": "/data/Metadata/plate_1.gcode",
                # As newer firmware does: each of the file's filaments' AMS slot (unit << 8 | slot), here the
                # one loaded (A2 when none is), so the app can take the file's grams per spool (#13).
                "mapping": [self.snow if self.snow != 0xFFFF else 0x0001], "plate_idx": 1,
                "mc_percent": self.percent, "mc_remaining_time": max(0, (100 - self.percent) * 2),
                "layer_num": self.total_layers * self.percent // 100, "total_layer_num": self.total_layers,
                "stg_cur": 0 if self.state == "RUNNING" else -1, "print_error": self.error,
                "nozzle_temper": round(self.nozzle, 2), "nozzle_target_temper": self.nozzle_target,
                "bed_temper": round(self.bed, 2), "bed_target_temper": self.bed_target,
                "fun": format(fun, "X"), "hms": self.hms,
                "lights_report": [{"node": "chamber_light", "mode": "on" if self.light else "off"}],
                # Bits 0-2: X, Y, Z homed; bit 8 (an SD card) keeps it from reading as "unknown".
                "home_flag": 0x107 if self.homed else 0x100,
                "cfg": format(self.cfg, "X"), "hw_switch_state": 2, "ams_status": 0x0100 if self.change else 0,
                "ams": {"ams": [{"id": "0", "info": "10001003", "humidity": "2", "humidity_raw": "43", "temp": "24.7",
                                 "dry_time": self.drying, "dry_setting": {"dry_temperature": 55 if self.drying else -1, "dry_duration": -1},
                                 "tray": self.trays}],
                        "tray_exist_bits": format(self.exist, "x"), "tray_now": "255", "insert_flag": True, "power_on_flag": False},
                "vir_slot": [self.external],
                "device": {"extruder": {"state": 1 | ((1 << 19) if self.change else 0), "info": [{
                    "id": 0, "info": 1034 if self.snow != 0xFFFF else 1032, "snow": self.snow, "spre": 0xFFFF,
                    "star": self.change[0] if self.change and self.change[0] is not None else 0xFFFF,
                    "stat": self.change[1][0] if self.change else 0, "temp": int(self.nozzle) | (self.nozzle_target << 16)}]}},
                **({"upgrade_state": {"new_version_state": 1, "ota_new_version_number": "01.03.00.00"}} if self.update else {}),
            }}

    def model_files(self):
        """What the file service lists in internal storage (made-up models)."""
        now = int(time.time())
        return [
            {"name": "Fake benchy.gcode.3mf", "path": "/cache/Fake benchy.gcode.3mf", "size": 2625211, "time": now - 3600},
            {"name": "Cable clips x12.gcode.3mf", "path": "/cache/Cable clips x12.gcode.3mf", "size": 1240000, "time": now - 86400},
        ]

    def toggle_developer_mode(self):
        with self.lock:
            self.developer_mode = not self.developer_mode
            return self.developer_mode

    def start_print(self):
        with self.lock:
            self.state, self.percent, self.error = "RUNNING", 0, 0
            self.nozzle_target, self.bed_target = 220, 60
            if self.spool_use:
                # Prints from A2 (21 % left) and uses 1 % a second, so "running low" (10 %) comes in 11 s.
                self.snow = 0x0001
                self.trays[1]["remain"] = 21

    def tick(self):
        with self.lock:
            if self.state == "RUNNING" and self.spool_use and self.snow != 0xFFFF:
                tray = self.trays[self.snow & 0xFF]
                tray["remain"] = max(0, tray["remain"] - 1)
            if self.state == "RUNNING":
                self.percent += 1
                if self.percent >= 100:
                    self.percent, self.state = 100, "FINISH"
                    self.nozzle_target = self.bed_target = 0
            if self.change:
                target, steps = self.change
                if len(steps) > 1:
                    self.change = (target, steps[1:])
                else:
                    self.snow = target if target is not None else 0xFFFF
                    self.change = None
            if self.drying:
                self.drying = max(0, self.drying - 1)
            self.nozzle += (max(self.nozzle_target, 24) - self.nozzle) * 0.3
            self.bed += (max(self.bed_target, 24) - self.bed) * 0.2

    def command(self, print_request):
        command = print_request.get("command")
        if not self.developer_mode:
            return {"print": {"command": command, "sequence_id": print_request.get("sequence_id"),
                              "result": "failed", "reason": "mqtt message verify failed"}}
        with self.lock:
            if command == "pause" and self.state == "RUNNING":
                self.state = "PAUSE"
            elif command == "resume" and self.state == "PAUSE":
                self.state = "RUNNING"
            elif command == "stop":
                self.state, self.error = "FAILED", 0x0300400C
                self.nozzle_target = self.bed_target = 0
            elif command == "project_file":
                # Print from storage: a model from its file list, by name; only when not printing already.
                name = print_request.get("file", "")
                known = [f["name"] for f in self.model_files()]
                if self.state in ("RUNNING", "PREPARE", "PAUSE") or name not in known:
                    return {"print": {"command": command, "sequence_id": print_request.get("sequence_id"),
                                      "result": "failed", "reason": "busy" if name in known else "no such file"}}
                print(f"print from storage: {name}, {print_request.get('param')}, use_ams={print_request.get('use_ams')}, "
                      f"ams_mapping={json.dumps(print_request.get('ams_mapping'))}, timelapse={print_request.get('timelapse')}", flush=True)
                self.job_name = print_request.get("subtask_name") or name
                self.state, self.percent, self.error = "RUNNING", 0, 0
                self.nozzle_target, self.bed_target = 220, 60
            elif command == "back_to_center":
                self.homed = True
            elif command == "ams_change_filament":
                # Studio's steps: heat (2), cut (3), pull back (4), push (5), purge (7), check (8), one a second.
                # 255 is also the external spool's number: only with slot 255 is it an unload.
                if print_request.get("target") == 255 and print_request.get("slot_id") == 255:
                    self.change = (None, [2, 3, 4])
                else:
                    unit, slot = print_request.get("ams_id", 0), print_request.get("slot_id", 0)
                    target = (unit << 8) | (0 if unit >= 254 else slot)
                    self.change = (target, ([2, 3, 4] if self.snow != 0xFFFF else [2]) + [5, 7, 8])
            elif command == "ams_filament_setting":
                tray = self.external if print_request.get("ams_id") in (254, 255) else self.trays[print_request.get("slot_id", 0)]
                tray.update({"tray_type": print_request.get("tray_type", ""), "tray_info_idx": print_request.get("tray_info_idx", ""),
                             "tray_color": print_request.get("tray_color", "FFFFFF00"), "tray_sub_brands": "",
                             "nozzle_temp_min": str(print_request.get("nozzle_temp_min", 0)),
                             "nozzle_temp_max": str(print_request.get("nozzle_temp_max", 0))})
                if not tray["tray_type"]:
                    tray.update({"tag_uid": "0000000000000000", "remain": 0})
            elif command == "ams_filament_drying":
                self.drying = print_request.get("duration", 0) * 60 if print_request.get("mode") == 1 else 0
            elif command == "ams_user_setting":
                for bit, key in ((0, "tray_read_option"), (1, "startup_read_option"), (17, "calibrate_remain_flag")):
                    self.cfg = self.cfg | (1 << bit) if print_request.get(key) else self.cfg & ~(1 << bit)
            elif command == "print_option" and "auto_switch_filament" in print_request:
                self.cfg = self.cfg | (1 << 18) if print_request["auto_switch_filament"] else self.cfg & ~(1 << 18)
            elif command == "gcode_line":
                line = print_request.get("param", "")
                if line.startswith("G28"):
                    self.homed = True
                for word, attr in (("M104 S", "nozzle_target"), ("M140 S", "bed_target")):
                    if line.startswith(word):
                        setattr(self, attr, int(line[len(word):].strip() or 0))
        result = "SUCCESS" if command == "gcode_line" else "success"
        return {"print": {"command": command, "sequence_id": print_request.get("sequence_id"), "result": result, "reason": ""}}


def serve_client(conn, printer, access_code):
    report_topic = f"device/{printer.serial}/report"
    request_topic = f"device/{printer.serial}/request"
    subscribed = threading.Event()
    write_lock = threading.Lock()

    def send(data):
        with write_lock:
            conn.sendall(data)

    def publish(obj):
        if subscribed.is_set():
            send(packet(PUBLISH << 4, string(report_topic) + json.dumps(obj, separators=(",", ":")).encode()))

    def read_exact(n):
        data = b""
        while len(data) < n:
            chunk = conn.recv(n - len(data))
            if not chunk:
                raise ConnectionError("client closed")
            data += chunk
        return data

    printer.clients.append(publish)
    try:
        while True:
            header = read_exact(1)[0]
            length, multiplier = 0, 1
            while True:
                digit = read_exact(1)[0]
                length += (digit & 0x7F) * multiplier
                if not digit & 0x80:
                    break
                multiplier *= 128
            body = read_exact(length)
            kind = header >> 4
            if kind == CONNECT:
                offset = 2 + struct.unpack("!H", body[:2])[0] + 1
                flags = body[offset]
                offset += 3
                fields = []
                while offset < len(body):
                    size = struct.unpack("!H", body[offset:offset + 2])[0]
                    fields.append(body[offset + 2:offset + 2 + size].decode())
                    offset += 2 + size
                username = fields[1] if flags & 0x80 else None
                password = fields[2] if flags & 0x40 else None
                ok = username == "bblp" and password == access_code
                send(packet(CONNACK << 4, bytes([0, 0 if ok else 5])))
                print(f"client connected: {'accepted' if ok else 'wrong access code'}", flush=True)
                if not ok:
                    return
            elif kind == SUBSCRIBE:
                packet_id = body[:2]
                topic_len = struct.unpack("!H", body[2:4])[0]
                topic = body[4:4 + topic_len].decode()
                granted = 0 if topic == report_topic else 0x80
                send(packet(SUBACK << 4, packet_id + bytes([granted])))
                if granted == 0:
                    subscribed.set()
            elif kind == PUBLISH:
                topic_len = struct.unpack("!H", body[:2])[0]
                topic = body[2:2 + topic_len].decode()
                payload_at = 2 + topic_len
                # QoS 1 or 2 (header bits 1-2): a packet id follows the topic; QoS 1 is acknowledged.
                qos = (header >> 1) & 3
                if qos:
                    packet_id = body[payload_at:payload_at + 2]
                    payload_at += 2
                    if qos == 1:
                        send(packet(PUBACK << 4, packet_id))
                if topic != request_topic:
                    continue
                request = json.loads(body[payload_at:])
                if request.get("pushing", {}).get("command") == "pushall":
                    publish(printer.report())
                if request.get("info", {}).get("command") == "get_version":
                    publish({"info": {"command": "get_version", "sequence_id": "0", "module": [
                        {"name": "ota", "product_name": "Bambu Lab P2S", "sw_ver": "01.03.00.00"}]}})
                if request.get("system", {}).get("command") == "ledctrl":
                    # The chamber light, as the slicers switch it; answered under "system" like a real printer.
                    system = request["system"]
                    print(f"command: ledctrl {system.get('led_mode')}", flush=True)
                    with printer.lock:
                        printer.light = system.get("led_mode") == "on"
                    publish({"system": {"command": "ledctrl", "sequence_id": system.get("sequence_id"), "result": "success"}})
                    publish(printer.report())
                if "print" in request:
                    print(f"command: {request['print'].get('command')} {request['print'].get('param', '').strip()}", flush=True)
                    publish(printer.command(request["print"]))
                    publish(printer.report())
            elif kind == PINGREQ:
                send(packet(PINGRESP << 4, b""))
            elif kind == DISCONNECT:
                return
    except (ConnectionError, OSError, ssl.SSLError):
        pass
    finally:
        if publish in printer.clients:
            printer.clients.remove(publish)
        conn.close()



CAMERA_REALM = "LIVE555 Streaming Media"


def h264_access_units(width=960, height=540, fps=15):
    """ffmpeg's test picture as H.264 (baseline, a keyframe a second, SPS and PPS before each), one access unit at
    a time as a list of NAL units without start codes. Real time (-re), as a camera sends it."""
    proc = subprocess.Popen(
        ["ffmpeg", "-loglevel", "error", "-re", "-f", "lavfi", "-i", f"testsrc=size={width}x{height}:rate={fps}",
         "-pix_fmt", "yuv420p", "-c:v", "libx264", "-preset", "ultrafast", "-tune", "zerolatency", "-profile:v", "baseline", "-g", str(fps),
         "-bf", "0", "-x264-params", "aud=1:repeat-headers=1", "-f", "h264", "-"],
        stdout=subprocess.PIPE, stdin=subprocess.DEVNULL,
    )
    buffer = b""
    unit = []
    try:
        while True:
            chunk = proc.stdout.read(8192)
            if not chunk:
                return
            buffer += chunk
            while True:
                first = buffer.find(b"\x00\x00\x01")
                if first < 0:
                    break
                second = buffer.find(b"\x00\x00\x01", first + 3)
                if second < 0:
                    break
                end = second - 1 if buffer[second - 1] == 0 else second
                nal = buffer[first + 3:end]
                buffer = buffer[end:]
                if not nal:
                    continue
                if nal[0] & 0x1F == 9:  # access unit delimiter: the last unit is complete
                    if unit:
                        yield unit
                    unit = []
                else:
                    unit.append(nal)
    finally:
        proc.kill()


def rtp_packets(unit, sequence, timestamp, ssrc=0x0000ABCD, payload_type=96, mtu=1400):
    """One access unit as RTP packets (single NAL or FU-A), the last with the marker bit."""
    pieces = []
    for nal in unit:
        if len(nal) <= mtu:
            pieces.append(nal)
            continue
        indicator = (nal[0] & 0xE0) | 28
        body = nal[1:]
        chunks = [body[i:i + mtu - 2] for i in range(0, len(body), mtu - 2)]
        for i, chunk in enumerate(chunks):
            header = (0x80 if i == 0 else 0) | (0x40 if i == len(chunks) - 1 else 0) | (nal[0] & 0x1F)
            pieces.append(bytes([indicator, header]) + chunk)
    packets = []
    for i, piece in enumerate(pieces):
        marker = 0x80 if i == len(pieces) - 1 else 0
        header = struct.pack(">BBHII", 0x80, marker | payload_type, (sequence + i) & 0xFFFF, timestamp & 0xFFFFFFFF, ssrc)
        packets.append(header + piece)
    return packets


def serve_camera(conn, access_code, port):
    """The printer's camera, as live555 on a P2S serves it over RTSPS: Digest sign-in as bblp with the access code,
    H.264 over RTP interleaved on the connection (channels 0-1), PAUSE and PLAY, keep-alives, TEARDOWN."""
    import base64
    lock = threading.Lock()
    nonce = hashlib.md5(str(time.time()).encode()).hexdigest()
    state = {"playing": False, "units": None, "session": "5A1E3C77", "closed": False}

    def send(data):
        with lock:
            conn.sendall(data)

    def answer(cseq, code="200 OK", headers=(), body=b""):
        lines = [f"RTSP/1.0 {code}", f"CSeq: {cseq}"] + list(headers)
        if body:
            lines.append(f"Content-Length: {len(body)}")
        send(("\r\n".join(lines) + "\r\n\r\n").encode() + body)

    def signed_in(method, headers):
        value = headers.get("authorization", "")
        if not value.startswith("Digest "):
            return False
        fields = dict((k.strip(), v.strip().strip('"')) for k, v in
                      (part.split("=", 1) for part in value[7:].split(",") if "=" in part))
        ha1 = hashlib.md5(f"bblp:{CAMERA_REALM}:{access_code}".encode()).hexdigest()
        ha2 = hashlib.md5(f"{method}:{fields.get('uri', '')}".encode()).hexdigest()
        return fields.get("username") == "bblp" and fields.get("nonce") == nonce and \
            fields.get("response") == hashlib.md5(f"{ha1}:{nonce}:{ha2}".encode()).hexdigest()

    def sender():
        sequence, timestamp = 1000, 90000 * 1000
        for unit in state["units"]:
            if state["closed"]:
                return
            if not state["playing"]:
                continue
            try:
                for packet in rtp_packets(unit, sequence, timestamp):
                    send(b"$" + bytes([0]) + struct.pack(">H", len(packet)) + packet)
            except OSError:
                return
            sequence += 1 + len(unit) * 4
            timestamp += 6000

    reader = conn.makefile("rb")
    try:
        while True:
            first = reader.read(1)
            if not first:
                return
            if first == b"$":  # the app's RTCP (receiver reports, keyframe requests)
                header = reader.read(3)
                reader.read(struct.unpack(">H", header[1:3])[0])
                continue
            if first in b"\r\n":
                continue
            request = [first + reader.readline()]
            while True:
                line = reader.readline()
                if not line or line in (b"\r\n", b"\n"):
                    break
                request.append(line)
            start = request[0].decode().split()
            method, uri = start[0], start[1]
            headers = {}
            for line in request[1:]:
                name, _, value = line.decode().partition(":")
                headers[name.strip().lower()] = value.strip()
            cseq = headers.get("cseq", "0")
            if method == "OPTIONS":
                answer(cseq, headers=["Public: OPTIONS, DESCRIBE, SETUP, TEARDOWN, PLAY, PAUSE, GET_PARAMETER, SET_PARAMETER"])
                continue
            if not signed_in(method, headers):
                answer(cseq, "401 Unauthorized", [f'WWW-Authenticate: Digest realm="{CAMERA_REALM}", nonce="{nonce}"'])
                continue
            if method == "DESCRIBE":
                if state["units"] is None:
                    state["units"] = h264_access_units()
                    first_unit = next(state["units"])
                    while not any(n[0] & 0x1F == 7 for n in first_unit):
                        first_unit = next(state["units"])
                    sps = next(n for n in first_unit if n[0] & 0x1F == 7)
                    pps = next(n for n in first_unit if n[0] & 0x1F == 8)
                    state["sprop"] = base64.b64encode(sps).decode() + "," + base64.b64encode(pps).decode()
                    state["profile"] = sps[1:4].hex()
                sdp = ("v=0\r\no=- 1 1 IN IP4 127.0.0.1\r\ns=Fake printer camera\r\nt=0 0\r\na=control:*\r\n"
                       "m=video 0 RTP/AVP 96\r\nc=IN IP4 0.0.0.0\r\na=rtpmap:96 H264/90000\r\n"
                       f"a=fmtp:96 packetization-mode=1;profile-level-id={state['profile']};sprop-parameter-sets={state['sprop']}\r\n"
                       "a=framerate:15\r\na=control:track1\r\n").encode()
                answer(cseq, headers=["Content-Type: application/sdp", f"Content-Base: rtsps://127.0.0.1:{port}/streaming/live/1/"], body=sdp)
            elif method == "SETUP":
                answer(cseq, headers=["Transport: RTP/AVP/TCP;unicast;interleaved=0-1", f"Session: {state['session']};timeout=60"])
            elif method == "PLAY":
                answer(cseq, headers=[f"Session: {state['session']}", "Range: npt=0.000-"])
                if not state["playing"] and state.get("sender") is None:
                    state["sender"] = threading.Thread(target=sender, daemon=True)
                    state["sender"].start()
                state["playing"] = True
            elif method == "PAUSE":
                state["playing"] = False
                answer(cseq, headers=[f"Session: {state['session']}"])
            elif method in ("GET_PARAMETER", "SET_PARAMETER"):
                answer(cseq, headers=[f"Session: {state['session']}"])
            elif method == "TEARDOWN":
                answer(cseq)
                return
            else:
                answer(cseq, "501 Not Implemented")
    except (OSError, StopIteration, ValueError, IndexError):
        pass
    finally:
        state["closed"] = True
        try:
            conn.close()
        except OSError:
            pass


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--port", type=int, default=8883)
    parser.add_argument("--bind", default="0.0.0.0", help="the address to listen on (127.0.0.1 with adb reverse keeps it off the network)")
    parser.add_argument("--serial", default="22E00FAKE000001")
    # Eight characters, as real printers' codes are: the file service's login has room for exactly eight.
    parser.add_argument("--access-code", default="testcod1")
    parser.add_argument("--developer-mode", choices=("on", "off"), default="on")
    parser.add_argument("--idle", action="store_true", help="start idle instead of mid-print")
    parser.add_argument("--alerts", action="store_true",
                        help="report two health messages (HMS 0C00_0300_0002_0013 serious, 0700_2300_0003_0001 a warning: real P2S codes)")
    parser.add_argument("--gcode", help="serve this G-code file as every plate's (to time a real one on a phone)")
    parser.add_argument("--update", action="store_true", help="report a waiting firmware update (01.03.00.00)")
    parser.add_argument("--camera-port", type=int, default=0,
                        help="serve the camera (RTSPS, ffmpeg's test picture) on this port; a P2S uses 322, which needs root")
    parser.add_argument("--spool-use", action="store_true",
                        help="new prints feed from A2 (21 %% left) and use 1 %% a second")
    parser.add_argument("--slots", help="the four AMS slots and the external spool, comma separated: RRGGBB (+RRGGBB for "
                        "several colours on one spool, @40 for 40 %% left), empty or unset; e.g. FF6A13@40,empty,FFFFFF,0ACC38+F72323,123456")
    parser.add_argument("--loaded", choices=("a1", "a2", "a3", "a4", "ext"), help="what is in the nozzle at the start")
    args = parser.parse_args()
    global GCODE_FILE
    GCODE_FILE = args.gcode

    workdir = tempfile.mkdtemp(prefix="fake-printer-")
    try:
        cert, key = f"{workdir}/cert.pem", f"{workdir}/key.pem"
        subprocess.run(
            ["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", key, "-out", cert,
             "-days", "2", "-subj", f"/CN={args.serial}/O=Fake BBL test printer"],
            check=True, capture_output=True,
        )
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.maximum_version = ssl.TLSVersion.TLSv1_2  # like P2S firmware
        context.load_cert_chain(cert, key)
        with open(cert) as handle:
            der = ssl.PEM_cert_to_DER_cert(handle.read())
        fingerprint = hashlib.sha256(der).hexdigest()
        shutil.rmtree(workdir, ignore_errors=True)  # the context keeps what it needs in memory

        printer = Printer(args.serial, args.developer_mode == "on", idle=args.idle, alerts=args.alerts, update=args.update)
        printer.fill(args.slots, args.loaded)
        printer.spool_use = args.spool_use

        def on_usr1(*_):
            print(f"developer mode {'on' if printer.toggle_developer_mode() else 'off'}", flush=True)

        def on_usr2(*_):
            printer.start_print()
            print("new print started", flush=True)

        def on_hup(*_):
            # Its two health messages on (or off), as if the printer had just raised them: a phone already
            # connected tells them in a notification (ones there at first sight count as known).
            with printer.lock:
                printer.hms = [] if printer.hms else [{"attr": 0x0C000300, "code": 0x00020013}, {"attr": 0x07002300, "code": 0x00030001}]
                on = bool(printer.hms)
            print(f"health messages {'raised' if on else 'cleared'}", flush=True)

        signal.signal(signal.SIGUSR1, on_usr1)
        signal.signal(signal.SIGUSR2, on_usr2)
        signal.signal(signal.SIGHUP, on_hup)

        def ticker():
            while True:
                time.sleep(1)
                printer.tick()
                for publish in list(printer.clients):
                    try:
                        publish(printer.report())
                    except OSError:
                        pass

        threading.Thread(target=ticker, daemon=True).start()

        def files_server():
            listener = socket.create_server((args.bind, FILES_PORT), reuse_port=False)
            while True:
                raw, _ = listener.accept()
                try:
                    conn = context.wrap_socket(raw, server_side=True)
                except (ssl.SSLError, OSError):
                    raw.close()
                    continue
                threading.Thread(target=serve_files, args=(conn, printer, args.access_code), daemon=True).start()

        threading.Thread(target=files_server, daemon=True).start()

        def camera_server():
            listener = socket.create_server((args.bind, args.camera_port), reuse_port=False)
            while True:
                raw, _ = listener.accept()
                try:
                    conn = context.wrap_socket(raw, server_side=True)
                except (ssl.SSLError, OSError):
                    raw.close()
                    continue
                threading.Thread(target=serve_camera, args=(conn, args.access_code, args.camera_port), daemon=True).start()

        if args.camera_port:
            threading.Thread(target=camera_server, daemon=True).start()
            print(f"camera on port {args.camera_port}", flush=True)
        server = socket.create_server((args.bind, args.port), reuse_port=False)
        print(f"fake printer {args.serial} on port {args.port}, developer mode {args.developer_mode}", flush=True)
        print(f"certificate sha256 {fingerprint}", flush=True)
        while True:
            raw, _ = server.accept()
            try:
                conn = context.wrap_socket(raw, server_side=True)
            except (ssl.SSLError, OSError):
                raw.close()
                continue
            threading.Thread(target=serve_client, args=(conn, printer, args.access_code), daemon=True).start()
    except KeyboardInterrupt:
        pass
    finally:
        shutil.rmtree(workdir, ignore_errors=True)


if __name__ == "__main__":
    main()
