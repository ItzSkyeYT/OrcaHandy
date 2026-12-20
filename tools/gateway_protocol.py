"""Validation helpers for the versioned native/Android gateway envelope.

This module is deliberately transport-agnostic. It validates messages at the
adapter boundary; it does not connect to Bambu Cloud or interpret vendor
payloads.
"""

import json
from typing import Any


SUPPORTED_VERSION = 1
# Must match GatewayEnvelopeDecoder.MAX_NESTING_DEPTH in the Kotlin core.
MAX_NESTING_DEPTH = 32
EVENT_TYPES = frozenset(
    {
        "auth_changed",
        "printer_changed",
        "status_changed",
        "job_changed",
        "command_finished",
        "gateway_error",
    }
)
REQUEST_TYPES = frozenset(
    {
        "list_printers",
        "list_files",
        "pause",
        "resume",
        "stop",
        "set_nozzle_temperature",
        "set_bed_temperature",
        "set_light",
        "set_fan",
        "set_speed",
        "move",
        "home",
        "extrude",
        "calibrate",
        "submit_print",
        "open_camera",
        "close_camera",
        # Filament and AMS ("Filament")
        "load_filament",
        "unload_filament",
        "set_slot_filament",
        "clear_slot_filament",
        "read_slot_rfid",
        "start_drying",
        "stop_drying",
        "set_ams_option",
    }
)
FORBIDDEN_KEYS = frozenset(
    {
        "raw_command",
        "raw_gcode",
        "mqtt_topic",
        "payload_passthrough",
        "access_code",
        "private_key",
        "secret",
        "token",
        "password",
        "authorization",
        "auth_header",
        "vendor_payload",
    }
)


class GatewayProtocolError(ValueError):
    """Raised when a bridge message is not a supported v1 envelope."""


def _reject_duplicate_keys(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
    result: dict[str, Any] = {}
    for key, value in pairs:
        if key in result:
            raise GatewayProtocolError(f"duplicate object key: {key}")
        result[key] = value
    return result


def _reject_nonstandard_number(value: str) -> None:
    raise GatewayProtocolError(f"non-standard number: {value}")


def _check_depth(value: Any) -> None:
    # Iterative so a hostile document cannot exhaust the Python stack here.
    stack = [(value, 1)]
    while stack:
        node, depth = stack.pop()
        if isinstance(node, (dict, list)):
            if depth > MAX_NESTING_DEPTH:
                raise GatewayProtocolError("nesting too deep")
            children = node.values() if isinstance(node, dict) else node
            stack.extend((child, depth + 1) for child in children)


def _check_forbidden_keys(value: Any) -> None:
    if isinstance(value, dict):
        for key, child in value.items():
            if key.lower() in FORBIDDEN_KEYS:
                raise GatewayProtocolError(f"forbidden field: {key}")
            _check_forbidden_keys(child)
    elif isinstance(value, list):
        for child in value:
            _check_forbidden_keys(child)


def validate_envelope(message: str | bytes) -> dict[str, Any]:
    """Parse and validate one v1 bridge message, returning its JSON object."""

    try:
        decoded = json.loads(
            message,
            object_pairs_hook=_reject_duplicate_keys,
            parse_constant=_reject_nonstandard_number,
        )
    except RecursionError as error:
        raise GatewayProtocolError("nesting too deep") from error
    except (GatewayProtocolError, TypeError, ValueError) as error:
        if isinstance(error, GatewayProtocolError):
            raise
        raise GatewayProtocolError(f"invalid JSON: {error}") from error

    _check_depth(decoded)

    if not isinstance(decoded, dict):
        raise GatewayProtocolError("envelope must be a JSON object")

    # `type(...) is int` rather than `==`: in Python `True == 1` and
    # `1.0 == 1`, and neither is a valid v1 version.
    version = decoded.get("version")
    if type(version) is not int or version != SUPPORTED_VERSION:
        raise GatewayProtocolError("unsupported protocol version")

    # Version negotiation happens before payload inspection so a future
    # version cannot accidentally be interpreted by this validator.
    _check_forbidden_keys(decoded)

    kind = decoded.get("kind")
    message_type = decoded.get("type")
    if not isinstance(kind, str) or kind not in {"event", "request", "response"}:
        raise GatewayProtocolError("unsupported message kind")
    if not isinstance(message_type, str):
        raise GatewayProtocolError("message type must be a string")
    if kind == "event" and message_type not in EVENT_TYPES:
        raise GatewayProtocolError("unsupported event type")
    if kind == "request" and message_type not in REQUEST_TYPES:
        raise GatewayProtocolError("unsupported request type")
    if kind == "response" and message_type not in REQUEST_TYPES | EVENT_TYPES:
        raise GatewayProtocolError("unsupported response type")

    payload = decoded.get("payload")
    if not isinstance(payload, dict):
        raise GatewayProtocolError("payload must be a JSON object")

    request_id = decoded.get("request_id")
    if request_id is not None and (not isinstance(request_id, str) or not request_id):
        raise GatewayProtocolError("request_id must be a non-empty string")

    return decoded


class HostAdapterHarness:
    """Small recording harness for adapter contract tests.

    A future OpenBamboo-backed host adapter can feed its normalized output into
    this harness before Android/JNI integration. The harness intentionally has
    no socket, cloud, printer, or credential behavior.
    """

    def __init__(self) -> None:
        self.accepted_messages: list[dict[str, Any]] = []

    def accept(self, message: str | bytes) -> dict[str, Any]:
        envelope = validate_envelope(message)
        self.accepted_messages.append(envelope)
        return envelope
