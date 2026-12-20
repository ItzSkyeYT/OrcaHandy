#!/usr/bin/env python3
"""On-device smoke test, driven through adb and uiautomator against tools/fake_printer.py.

The demo printers are gone from the app (issue #38), so everything runs against
the pretend printer on this PC (test values only; the emulator reaches it as
10.0.2.2). Installs the debug APK on an *emulator*, launches it, adds the pretend
printer through the real form, and walks the main flows on its page: live status,
the printer's health messages and firmware note, the share button, pause and
resume, the stop confirmation, the drying warning for a mixed AMS, and the
two-pane landscape layout. Then it removes the printer again and checks the
crash buffer.

It refuses any serial that does not start with "emulator-", so it can never
touch a physical phone. It does not uninstall apps or clear data, and it only
removes the printer it added (its own serial, never one already there).

Usage:
    tools/smoke_emulator.py --serial emulator-5554
"""

import argparse
import os
import re
import signal
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = "dev.skye.orcahandy"
ACTIVITY = f"{PACKAGE}/{PACKAGE}.app.MainActivity"


class Device:
    def __init__(self, adb: str, serial: str) -> None:
        self.base = [adb, "-s", serial]

    def run(self, *args: str, check: bool = True) -> str:
        result = subprocess.run(self.base + list(args), capture_output=True, text=True, check=check)
        return result.stdout

    def nodes(self) -> list[tuple[str, int, int]]:
        self.run("shell", "uiautomator", "dump", "/sdcard/orca_smoke.xml")
        xml = subprocess.run(
            self.base + ["exec-out", "cat", "/sdcard/orca_smoke.xml"], capture_output=True, check=True
        ).stdout
        found = []
        for node in ET.fromstring(xml).iter("node"):
            label = node.get("text") or node.get("content-desc") or ""
            if label:
                x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds", "")))
                found.append((label, (x1 + x2) // 2, (y1 + y2) // 2))
        return found

    def wait_for(self, text: str, timeout: float = 15.0) -> tuple[str, int, int]:
        deadline = time.monotonic() + timeout
        while True:
            for node in self.nodes():
                if node[0] == text:
                    return node
            if time.monotonic() > deadline:
                raise AssertionError(f"timed out waiting for {text!r}")
            time.sleep(0.5)

    def scroll_to(self, text: str, swipes: int = 6) -> None:
        """Lazy lists only compose what is on screen, so swipe up until [text] appears."""
        for _ in range(swipes):
            if any(node[0] == text for node in self.nodes()):
                return
            self.run("shell", "input", "swipe", "540", "1800", "540", "700", "300")
            time.sleep(0.8)
        self.wait_for(text, timeout=2.0)

    def wait_for_start(self, prefix: str, timeout: float = 15.0) -> tuple[str, int, int]:
        """Like [wait_for], for a label that starts with [prefix] (it goes on with live values)."""
        deadline = time.monotonic() + timeout
        while True:
            for node in self.nodes():
                if node[0].startswith(prefix):
                    return node
            if time.monotonic() > deadline:
                raise AssertionError(f"timed out waiting for something starting {prefix!r}")
            time.sleep(0.5)

    def switched_on(self, label: str) -> bool | None:
        """Whether the switch row showing [label] is on (a checkable node with the label inside), or None."""
        self.run("shell", "uiautomator", "dump", "/sdcard/orca_smoke.xml")
        xml = subprocess.run(self.base + ["exec-out", "cat", "/sdcard/orca_smoke.xml"], capture_output=True, check=True).stdout
        for node in ET.fromstring(xml).iter("node"):
            if node.get("checkable") != "true":
                continue
            texts = [n.get("text") or n.get("content-desc") or "" for n in node.iter("node")]
            if any(label in t for t in texts):
                return node.get("checked") == "true"
        return None

    def find_anywhere(self, text: str) -> None:
        """Brings [text] on screen, scrolling up first, then down (a card may have pushed it either way)."""
        for direction in (("540", "700", "540", "2000"), ("540", "2000", "540", "700")):
            for _ in range(6):
                if any(node[0] == text for node in self.nodes()):
                    return
                self.run("shell", "input", "swipe", *direction, "300")
                # A tap during the fling only stops it: let the list settle first.
                time.sleep(0.8)
        self.wait_for(text, timeout=2.0)

    def tap_desc_start(self, start: str) -> None:
        """Taps the first node whose label starts with [start] (a drawing's description), a third from its left."""
        deadline = time.monotonic() + 10
        while time.monotonic() < deadline:
            self.run("shell", "uiautomator", "dump", "/sdcard/orca_smoke.xml")
            xml = subprocess.run(self.base + ["exec-out", "cat", "/sdcard/orca_smoke.xml"], capture_output=True, check=True).stdout
            for node in ET.fromstring(xml).iter("node"):
                label = node.get("text") or node.get("content-desc") or ""
                if label.startswith(start):
                    x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
                    # The third spool (A3) of the drawing: about 40 % across, 45 % down.
                    self.run("shell", "input", "tap", str(x1 + (x2 - x1) * 40 // 100), str(y1 + (y2 - y1) * 45 // 100))
                    return
            time.sleep(0.5)
        raise AssertionError(f"nothing labelled {start!r}...")

    def tap_scene_slot(self, start: str, slot: int) -> None:
        """Taps spool [slot] (0 = A1) of the AMS drawing labelled [start], scrolling it fully into view."""
        for _ in range(6):
            self.run("shell", "uiautomator", "dump", "/sdcard/orca_smoke.xml")
            xml = subprocess.run(self.base + ["exec-out", "cat", "/sdcard/orca_smoke.xml"], capture_output=True, check=True).stdout
            for node in ET.fromstring(xml).iter("node"):
                label = node.get("text") or node.get("content-desc") or ""
                if not label.startswith(start):
                    continue
                x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
                # The drawing keeps the printer's proportions: 100 units wide, 69 high; spools from 6 units,
                # 15.25 apart, centred 6.4 into each; their middle 31 units down.
                if y2 - y1 >= (x2 - x1) * 60 // 100:
                    across = 6 + 15.25 * slot + 6.4
                    self.run("shell", "input", "tap", str(int(x1 + (x2 - x1) * across / 100)), str(y1 + (y2 - y1) * 45 // 100))
                    return
            self.run("shell", "input", "swipe", "540", "1500", "540", "900", "300")
            time.sleep(0.8)
        raise AssertionError(f"the drawing {start!r} never came fully into view")

    def tap_last(self, text: str) -> None:
        """Taps the last node labelled [text] (a dialog's button after its title of the same words)."""
        self.wait_for(text)
        _, x, y = [node for node in self.nodes() if node[0] == text][-1]
        self.run("shell", "input", "tap", str(x), str(y))

    def tap(self, text: str) -> None:
        _, x, y = self.wait_for(text)
        self.run("shell", "input", "tap", str(x), str(y))

    def type_into(self, field_label: str, text: str) -> None:
        """Taps the field labelled [field_label] and types [text] (letters, digits, dots only)."""
        self.tap(field_label)
        time.sleep(0.4)
        self.run("shell", "input", "text", text)

    def back(self) -> None:
        self.run("shell", "input", "keyevent", "KEYCODE_BACK")


SMOKE_SERIAL = "22E00SMOKE00001"
SMOKE_CODE = "testcod1"  # 8 characters, as real access codes (the file service login has room for 8)
SMOKE_NAME = "Smoke P2S"


def step(name: str, action) -> None:
    action()
    print(f"PASS  {name}")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--serial", required=True, help="adb serial of an emulator, e.g. emulator-5554")
    parser.add_argument("--adb", default=str(Path.home() / "Android/Sdk/platform-tools/adb"))
    parser.add_argument("--apk", default=str(ROOT / "app/build/outputs/apk/debug/app-debug.apk"))
    parser.add_argument("--shots", help="a folder for screenshots of the main screens (queue, start dialog)")
    args = parser.parse_args()

    if not args.serial.startswith("emulator-"):
        print(f"refusing to run on {args.serial!r}: only emulators are allowed", file=sys.stderr)
        return 2
    if not Path(args.apk).is_file():
        print(f"APK not found: {args.apk} (build it first)", file=sys.stderr)
        return 2

    device = Device(args.adb, args.serial)

    def shot(name: str) -> None:
        if args.shots:
            png = subprocess.run(device.base + ["exec-out", "screencap", "-p"], capture_output=True, check=True).stdout
            Path(args.shots).mkdir(parents=True, exist_ok=True)
            (Path(args.shots) / f"{name}.png").write_bytes(png)

    def to_list() -> None:
        """Back to the printer list. With one printer the app opens straight on it ("Open on" in
        Appearance), also after a removal; its own Back button leads to the list (a system back
        too early would leave the app)."""
        deadline = time.monotonic() + 20
        relaunched = False
        while time.monotonic() < deadline:
            labels = [node[0] for node in device.nodes()]
            # The list itself, not Settings > Printers (which has "Add a printer" too); with no printers
            # yet (a fresh install), its "Connect your Bambu printer" card.
            if ("Add a printer" in labels or "Add on this network" in labels) and "Account" in labels:
                return
            if "Back" in labels:
                device.tap("Back")
            elif "Close" in labels:
                # A full-screen sheet left open (the Start print screen): its X.
                device.tap("Close")
            elif not relaunched and not any(label in labels for label in ("Printers", "Account")):
                # Just after boot the launcher can come back over the app: bring it to the front once.
                relaunched = True
                device.run("shell", "am", "start", "-W", "-n", ACTIVITY)
            time.sleep(1)
        device.wait_for("Add a printer")

    def remove_printer() -> None:
        """From the smoke printer's page: removes it from the app, back on the printer list."""
        device.tap("More options")
        device.tap("Printer settings")
        device.scroll_to("Remove from this phone")
        device.tap("Remove from this phone")
        device.tap("Remove")
        time.sleep(1.5)
        to_list()
    # A health message and a waiting update, so their cards can be checked too.
    printer = subprocess.Popen(
        [sys.executable, "-I", str(ROOT / "tools/fake_printer.py"), "--serial", SMOKE_SERIAL,
         "--access-code", SMOKE_CODE, "--alerts", "--update", "--spool-use"],
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
    )
    added = False
    try:
        assert printer.stdout is not None
        line = printer.stdout.readline()
        if "fake printer" not in line:
            raise AssertionError(f"fake printer did not start: {line!r}")
        # Its log, kept as it comes (read at the end, a full pipe could block it).
        import threading
        printer_log: list[str] = []
        def keep_log() -> None:
            for text in iter(printer.stdout.readline, ""):
                printer_log.append(text)

        threading.Thread(target=keep_log, daemon=True).start()
        step("install", lambda: device.run("install", "-r", args.apk))
        # A fresh install hasn't been allowed notifications; the alert steps need them.
        device.run("shell", "pm", "grant", PACKAGE, "android.permission.POST_NOTIFICATIONS", check=False)
        device.run("shell", "am", "force-stop", PACKAGE)
        device.run("logcat", "-c", "-b", "crash")
        step("launch", lambda: device.run("shell", "am", "start", "-W", "-n", ACTIVITY))

        def add() -> None:
            nonlocal added
            to_list()
            if any(node[0] == SMOKE_NAME for node in device.nodes()):
                # Left by an earlier run of this test that stopped half-way: its own, so it goes first.
                device.tap(SMOKE_NAME)
                remove_printer()
            if any(node[0] == "Add on this network" for node in device.nodes()):
                # No printers yet: the empty list's own button.
                device.tap("Add on this network")
            else:
                device.scroll_to("Add a printer")
                device.tap("Add a printer")
            time.sleep(1)
            if any(node[0] == "On this network" for node in device.nodes()):
                device.tap("On this network")
            device.wait_for("Connect")
            device.type_into("Name (optional)", "Smoke")
            device.run("shell", "input", "text", "%sP2S")
            device.type_into("IP address", "10.0.2.2")
            device.type_into("Serial number", SMOKE_SERIAL)
            device.type_into("Access code", SMOKE_CODE)
            device.run("shell", "input", "keyevent", "KEYCODE_ENTER")  # Done: hides the keyboard and connects
            device.wait_for("Found Bambu Lab P2S", timeout=30)
            device.tap("Save printer")
            added = True
            # A new printer offers a Cam phone as a second view.
            time.sleep(2)
            if any(node[0] == "Not now" for node in device.nodes()):
                device.tap("Not now")
            to_list()
            device.wait_for(SMOKE_NAME, timeout=20)

        step("add the pretend printer through the form", add)

        def page() -> None:
            device.tap(SMOKE_NAME)
            device.wait_for("Status: Printing", timeout=20)
            device.wait_for("Share the print as a picture")
            device.scroll_to("The printer reports 2 problems")
            device.wait_for("Serious · Camera and AI checks")
            device.wait_for_start("Firmware 01.03.00.00 for")
            device.run("shell", "input", "swipe", "540", "700", "540", "2000", "300")
            device.run("shell", "input", "swipe", "540", "700", "540", "2000", "300")

        step("printer page: live status, health messages, firmware note, share", page)

        def ams_card() -> None:
            # The AMS drawn as the printer's own screen draws it; a spool's menu on a tap.
            device.scroll_to("Filament")
            device.run("shell", "input", "swipe", "540", "1600", "540", "900", "300")
            time.sleep(1)
            shot("ams-card")
            device.tap_desc_start("AMS A:")
            time.sleep(1)
            shot("ams-menu")
            device.wait_for("More…")
            device.run("shell", "input", "keyevent", "4")
            time.sleep(1)

        step("the AMS card, drawn like the printer's screen, with its spool menu", ams_card)

        def files() -> None:
            # Listed by the pretend printer's file service on port 6000 (internal storage).
            device.scroll_to("On this printer")
            device.wait_for_start("Fake benchy", timeout=20)
            device.wait_for_start("Cable clips x12")
            # The print queue (issue #26): add both, move one, take both out again.
            for label in ("Add Fake benchy to the queue", "Add Cable clips x12 to the queue"):
                device.find_anywhere(label)
                device.tap(label)
            device.find_anywhere("2 prints waiting")
            shot("queue")
            # The finished print's notification button: the same intent opens the plate question at once.
            prefs = device.run("shell", "run-as", PACKAGE, "cat", "shared_prefs/orca_mobile_printers.xml", check=False)
            ids = re.search(r'name="ids">([^<]*)<', prefs)
            if ids:
                printer_id = ids.group(1).split(",")[-1]
                device.run("shell", "am", "start", "-n", ACTIVITY, "--es", "dev.skye.orcahandy.extra.PRINTER_ID", printer_id,
                           "--ez", "dev.skye.orcahandy.extra.START_NEXT", "true")
                device.wait_for("Is the plate clear?", timeout=10)
                device.tap("Not yet")
            # Start next asks about the plate first, then the Start print screen (closed here).
            device.tap("Start next")
            device.wait_for("Is the plate clear?")
            shot("plate-clear")
            device.tap("It's clear")
            device.wait_for("Start print")
            shot("start-from-queue")
            device.tap("Close")
            for label in ("Move Cable clips x12 earlier", "Take Fake benchy out of the queue"):
                device.find_anywhere(label)
                device.tap(label)
            device.find_anywhere("1 print waiting")
            device.tap("Take Cable clips x12 out of the queue")
            time.sleep(1)
            if any(node[0].endswith("waiting") for node in device.nodes()):
                raise AssertionError("the queue didn't empty")
            for _ in range(4):
                device.run("shell", "input", "swipe", "540", "700", "540", "2000", "300")

        step("the printer's files are listed (port 6000) and queued", files)

        def pause_resume() -> None:
            # The pretend print runs fast and may have finished by now: start a new one (SIGUSR2).
            os.kill(printer.pid, signal.SIGUSR2)
            device.wait_for("Status: Printing", timeout=20)
            # A tap during a redraw can miss: once more if nothing happened (a second pause changes nothing).
            for attempt in range(2):
                device.tap("Pause")
                try:
                    device.wait_for("Status: Paused", timeout=10)
                    break
                except AssertionError:
                    if attempt == 1:
                        raise
            device.tap("Resume")
            device.wait_for("Status: Printing", timeout=20)

        step("pause and resume round-trip", pause_resume)

        def pause_from_notification() -> None:
            # Issue #21: the running print's notification has Pause (and then Resume) of its own.
            device.run("shell", "cmd", "statusbar", "expand-notifications")
            try:
                time.sleep(2)
                device.wait_for("Pause", timeout=10)
                shot("notification-pause")
                device.tap_last("Pause")
                device.wait_for("Resume", timeout=20)
                shot("notification-resume")
            finally:
                device.run("shell", "cmd", "statusbar", "collapse")
                time.sleep(1)
            device.wait_for("Status: Paused", timeout=20)
            device.tap("Resume")
            device.wait_for("Status: Printing", timeout=20)
            # Its Camera button opens the printer's camera fullscreen.
            device.run("shell", "cmd", "statusbar", "expand-notifications")
            try:
                time.sleep(2)
                device.wait_for("Camera", timeout=10)
                device.tap_last("Camera")
            finally:
                time.sleep(1)
                device.run("shell", "cmd", "statusbar", "collapse")
            device.wait_for("Close fullscreen", timeout=15)
            shot("notification-camera")
            device.tap("Close fullscreen")

        step("pause from the running print's notification", pause_from_notification)

        def low_spool() -> None:
            # Issue #16: a new print feeds from A2 (21 %), which the pretend printer uses up at 1 % a second.
            # Stopped first: each heads-up comes once per print, and a print only starts again after idle.
            device.wait_for("Status: Printing", timeout=20)
            device.tap("Stop")
            device.tap("Stop print")
            # A stopped print (failed with Bambu's "cancelled" code) shows as idle.
            device.wait_for("Status: Idle", timeout=20)
            os.kill(printer.pid, signal.SIGUSR2)
            deadline = time.time() + 45
            while time.time() < deadline:
                if "Spool running low" in device.run("shell", "dumpsys", "notification", "--noredact", check=False):
                    break
                time.sleep(2)
            else:
                raise AssertionError("no 'Spool running low' notification within 45 s")
            # Issue #20: the list card names the spool it's printing from.
            to_list()
            device.wait_for("A2 · PLA Basic", timeout=15)
            shot("list-filament")
            device.tap(SMOKE_NAME)
            device.wait_for_start("Status: ", timeout=20)

        step("a spool running low during a print notifies", low_spool)

        def stop_needs_confirmation() -> None:
            os.kill(printer.pid, signal.SIGUSR2)
            device.wait_for("Status: Printing", timeout=20)
            device.tap("Stop")
            device.wait_for("Stop this print?")
            device.tap("Keep printing")
            device.wait_for("Status: Printing")

        step("stop asks for confirmation and can be cancelled", stop_needs_confirmation)

        def drying() -> None:
            device.scroll_to("More")
            device.tap("More")
            device.tap("Dry")
            # The temperatures depend on whether it prints (Bambu dries cooler during a print).
            device.wait_for_start("This AMS holds PLA (")
            device.tap("Cancel")
            # Back to the printer page with the app's own Back (a dialog left open needs one more).
            for _ in range(3):
                time.sleep(1)
                labels = [node[0] for node in device.nodes()]
                if any(label.startswith("Status: ") for label in labels):
                    break
                if "Cancel" in labels:
                    device.tap("Cancel")
                elif "Back" in labels:
                    device.tap("Back")
            device.wait_for_start("Status: ", timeout=20)

        step("drying a mixed AMS warns", drying)

        def landscape() -> None:
            # Rotate, check the two-pane layout, and always put the settings back.
            before = (
                device.run("shell", "settings", "get", "system", "accelerometer_rotation").strip(),
                device.run("shell", "settings", "get", "system", "user_rotation").strip(),
            )
            try:
                device.run("shell", "settings", "put", "system", "accelerometer_rotation", "0")
                device.run("shell", "settings", "put", "system", "user_rotation", "1")
                # Two panes: the print on the left, the controls on the right. Checked by position.
                _, x, _ = device.wait_for("Temperature")
                size = device.run("shell", "wm", "size").strip().splitlines()[-1].split(":")[-1]
                width = max(int(v) for v in size.strip().split("x"))
                if x < width // 2:
                    raise AssertionError(f"detail is not in two panes: 'Temperature' at x={x} of {width}")
            finally:
                device.run("shell", "settings", "put", "system", "user_rotation", before[1] or "0")
                device.run("shell", "settings", "put", "system", "accelerometer_rotation", before[0] or "1")
            device.wait_for_start("Status: ", timeout=20)

        step("landscape: two-pane printer page", landscape)

        def print_from_queue() -> None:
            # Switch on the experimental print start (Settings > Printers), then come back to the printer.
            to_list()
            device.tap("Account")
            device.find_anywhere("Printers")
            device.tap("Printers")
            device.find_anywhere("Start prints from this phone (experimental)")
            # Kept between runs: only switched on when it's off.
            if device.switched_on("Start prints from this phone") is not True:
                device.tap("Start prints from this phone (experimental)")
                time.sleep(1)
            if device.switched_on("Start prints from this phone") is not True:
                raise AssertionError("the experimental print start didn't switch on")
            to_list()
            device.tap(SMOKE_NAME)
            device.wait_for_start("Status: ", timeout=20)
            # Stop the running pretend print, so the printer takes the next one.
            os.kill(printer.pid, signal.SIGUSR2)
            device.wait_for("Status: Printing", timeout=20)
            device.tap("Stop")
            device.tap("Stop print")
            device.wait_for_start("Status: ", timeout=20)
            time.sleep(2)
            device.find_anywhere("Add Cable clips x12 to the queue")
            device.tap("Add Cable clips x12 to the queue")
            device.find_anywhere("Start next")
            device.tap("Start next")
            device.tap("It's clear")
            device.wait_for("Start print")
            # The file's plates read from the printer, a spool per filament on the AMS drawing.
            device.wait_for("Plate 2", timeout=20)
            device.tap("Plate 2")
            time.sleep(1)
            shot("start-print")
            # Plate 2 wants PETG (filament 3) and white PLA (filament 2): A4 is the PETG, A1 the first PLA.
            device.wait_for("A4")
            device.wait_for("A1")
            # The double warning: PETG picked for the PLA.
            device.tap("PLA")
            device.tap_scene_slot("AMS A:", 3)
            device.wait_for("A4 holds PETG; this plate wants PLA.")
            shot("start-print-mismatch")
            device.tap_last("Start print")
            device.wait_for("Print with another material?")
            device.tap("Change")
            device.tap("PLA")
            device.tap_scene_slot("AMS A:", 0)
            time.sleep(1)
            device.tap_last("Start print")
            # The printer prints it, and it leaves the queue.
            deadline = time.monotonic() + 20
            while time.monotonic() < deadline:
                labels = [node[0] for node in device.nodes()]
                if any(label.startswith("Cable clips x12") for label in labels) and not any(label.endswith("waiting") for label in labels):
                    break
                time.sleep(1)
            else:
                raise AssertionError("the queued print didn't start, or stayed in the queue")
            device.wait_for("Status: Printing", timeout=20)
            shot("printing-from-queue")
            started = [line for line in printer_log if line.startswith("print from storage: Cable clips x12")]
            if not started or "Metadata/plate_2.gcode" not in started[-1] or "ams_mapping=[-1, 0, 3]" not in started[-1]:
                raise AssertionError(f"the printer got {started[-1:] or 'no start'}, wanted plate 2 with [-1, 0, 3]")

        step("start a print from the queue (experimental)", print_from_queue)

        def printer_alerts() -> None:
            # Issue #20: one printer's alerts, in its own settings.
            device.tap("More options")
            device.tap("Printer settings")
            device.tap("Alerts")
            device.wait_for(f"Alerts from {SMOKE_NAME}")
            device.tap("Nothing")
            device.wait_for("Nothing")
            shot("printer-alerts")
            device.tap("Alerts")
            device.tap("Everything")
            device.wait_for("Everything")
            device.run("shell", "input", "keyevent", "4")
            device.wait_for("More options")

        step("a printer's own alerts choice", printer_alerts)

        def remove() -> None:
            nonlocal added
            remove_printer()
            added = False
            time.sleep(1.5)
            if any(node[0] == SMOKE_NAME for node in device.nodes()):
                raise AssertionError(f"{SMOKE_NAME!r} is still listed")

        step("remove the printer again", remove)

        def healthy() -> None:
            if not device.run("shell", "pidof", PACKAGE, check=False).strip():
                raise AssertionError("app process is not running")
            crashes = device.run("logcat", "-d", "-b", "crash")
            if PACKAGE in crashes:
                raise AssertionError("crash buffer mentions the app:\n" + crashes[-2000:])

        step("no crash, process alive", healthy)
    except (AssertionError, subprocess.CalledProcessError) as error:
        print(f"FAIL  {error}", file=sys.stderr)
        if added:
            print(f"note: {SMOKE_NAME!r} is still on the emulator; remove it before the next run", file=sys.stderr)
        shot("failure")
        print(f"fake printer still running: {printer.poll() is None} (exit {printer.poll()})", file=sys.stderr)
        printer.terminate()
        time.sleep(0.5)
        log = locals().get("printer_log") or []
        print("fake printer said, last lines:\n" + "".join(log[-16:]), file=sys.stderr)
        return 1
    finally:
        if printer.poll() is None:
            printer.terminate()
            printer.wait(timeout=10)
    print("smoke test: OK")
    return 0


if __name__ == "__main__":
    sys.exit(main())
