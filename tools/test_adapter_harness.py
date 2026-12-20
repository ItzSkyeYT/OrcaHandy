#!/usr/bin/env python3
"""Host-only tests for the v1 adapter boundary."""

import json
import unittest
from pathlib import Path

from gateway_protocol import GatewayProtocolError, HostAdapterHarness, validate_envelope


FIXTURE = Path(__file__).resolve().parents[1] / "core/src/androidHostTest/resources/protocol/gateway-v1-envelopes.json"


class GatewayProtocolTests(unittest.TestCase):
    def test_accepts_read_only_status_event(self) -> None:
        message = '{"version":1,"kind":"event","type":"status_changed","payload":{"printer_id":"opaque","connection":"CONNECTED","state":"IDLE","observed_at_epoch_ms":1000}}'
        envelope = validate_envelope(message)
        self.assertEqual("status_changed", envelope["type"])

    def test_accepts_typed_pause_request(self) -> None:
        message = '{"version":1,"kind":"request","type":"pause","request_id":"op-1","payload":{"printer_id":"opaque"}}'
        envelope = validate_envelope(message)
        self.assertEqual("op-1", envelope["request_id"])

    def test_rejects_unsupported_version_before_payload_use(self) -> None:
        message = '{"version":2,"kind":"event","type":"status_changed","payload":{"raw_gcode":"M105"}}'
        with self.assertRaisesRegex(GatewayProtocolError, "version"):
            validate_envelope(message)

    def test_rejects_raw_vendor_controls_even_when_nested(self) -> None:
        message = '{"version":1,"kind":"request","type":"pause","payload":{"printer_id":"opaque","options":{"raw_command":"publish"}}}'
        with self.assertRaisesRegex(GatewayProtocolError, "forbidden"):
            validate_envelope(message)

    def test_rejects_unknown_type_and_duplicate_keys(self) -> None:
        with self.assertRaisesRegex(GatewayProtocolError, "event type"):
            validate_envelope('{"version":1,"kind":"event","type":"raw_command","payload":{}}')
        with self.assertRaisesRegex(GatewayProtocolError, "duplicate"):
            validate_envelope('{"version":1,"kind":"event","type":"gateway_error","version":1,"payload":{}}')

    def test_harness_records_only_valid_messages(self) -> None:
        harness = HostAdapterHarness()
        harness.accept('{"version":1,"kind":"event","type":"auth_changed","payload":{"state":"SIGNED_IN"}}')
        self.assertEqual(1, len(harness.accepted_messages))
        with self.assertRaises(GatewayProtocolError):
            harness.accept('{"version":1,"kind":"request","type":"unknown","payload":{}}')
        self.assertEqual(1, len(harness.accepted_messages))

    def test_pathological_nesting_is_a_protocol_error_not_a_crash(self) -> None:
        with self.assertRaisesRegex(GatewayProtocolError, "nesting too deep"):
            validate_envelope("[" * 100_000)


class SharedFixtureTests(unittest.TestCase):
    """The Kotlin decoder runs the same file; both sides must agree."""

    def test_every_shared_case(self) -> None:
        cases = json.loads(FIXTURE.read_text(encoding="utf-8"))["cases"]
        self.assertGreater(len(cases), 0)
        for case in cases:
            with self.subTest(case["name"]):
                if case["accept"]:
                    validate_envelope(case["message"])
                else:
                    with self.assertRaises(GatewayProtocolError) as caught:
                        validate_envelope(case["message"])
                    self.assertIn(case["reason"], str(caught.exception))


if __name__ == "__main__":
    unittest.main()
