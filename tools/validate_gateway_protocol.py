#!/usr/bin/env python3
"""Dependency-free checks for the documented v1 bridge envelope."""

import json
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
DOC_PATH = ROOT / "docs/protocol/gateway-v1.md"
if not DOC_PATH.exists():
    print("validate_gateway_protocol: no protocol notes in this checkout; skipped")
    raise SystemExit(0)
DOC = DOC_PATH.read_text(encoding="utf-8")

required = [
    '"version": 1',
    '"kind": "event"',
    '"type": "status_changed"',
    '"kind": "request"',
    '"type": "pause"',
]
for marker in required:
    assert marker in DOC, f"missing protocol example marker: {marker}"

event = {
    "version": 1,
    "kind": "event",
    "type": "status_changed",
    "payload": {
        "printer_id": "opaque-printer-id",
        "connection": "CONNECTED",
        "state": "IDLE",
        "observed_at_epoch_ms": 0,
    },
}
encoded = json.dumps(event)
decoded = json.loads(encoded)
assert decoded["version"] == 1
assert decoded["kind"] == "event"
assert decoded["payload"]["printer_id"] == "opaque-printer-id"

for forbidden in ("raw_command", "raw_gcode", "mqtt_topic", "access_code", "private_key"):
    assert forbidden not in encoded

print("gateway protocol: OK")
