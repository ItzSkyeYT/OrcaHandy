#!/usr/bin/env python3
"""Drive native/plugin-host over its framed-JSON protocol.

The protocol is plugin-host's v0: length-prefixed JSON on stdin/stdout.

  selftest  run plugin-host against the fake plugin and check the protocol rules
  g0        gate G0/G1 against a real plugin:
            load, init, start, update_cert. No login, no printer, no secrets.

Add --runner qemu-x86_64 to run plugin-host under the emulator (gate G1).
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import queue
import shlex
import struct
import subprocess
import sys
import tempfile
import threading
import time
from pathlib import Path

MAX_FRAME = 1 << 20


class HostError(RuntimeError):
    pass


def system_resolver(name: str) -> tuple[str, list[str]]:
    """Answers a dns_query with this machine's resolver."""
    import socket
    try:
        infos = socket.getaddrinfo(name, None)
    except socket.gaierror as exc:
        if exc.errno in (socket.EAI_NONAME, getattr(socket, "EAI_NODATA", -5)):
            return "notfound", []
        return "tryagain", []
    addrs: list[str] = []
    for info in infos:
        if info[4][0] not in addrs:
            addrs.append(info[4][0])
    return "ok", addrs


class Host:
    def __init__(self, argv: list[str], env: dict[str, str] | None = None,
                 resolver=system_resolver):
        self.argv = argv
        self.proc = subprocess.Popen(
            argv,
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            env=env,
        )
        self._frames: queue.Queue = queue.Queue()
        self.raw = bytearray()  # every byte received on the protocol stream
        self.stderr = bytearray()
        self.events: list[dict] = []
        self.media: list[dict] = []  # media frames (bit 31 of the length): kind, flags, pts, size
        self.dns_log: list[dict] = []
        self._resolver = resolver
        self._next_id = 1
        self._id_lock = threading.Lock()
        self._write_lock = threading.Lock()
        self._async_ids: set[int] = set()
        threading.Thread(target=self._read_frames, daemon=True).start()
        threading.Thread(target=self._read_stderr, daemon=True).start()

    def _new_id(self) -> int:
        with self._id_lock:
            rid = self._next_id
            self._next_id += 1
            return rid

    def _answer_dns(self, query: dict) -> None:
        name = str(query.get("name", ""))
        status, addrs = self._resolver(name)
        self.dns_log.append({"name": name, "status": status, "addresses": len(addrs)})
        rid = self._new_id()
        with self._id_lock:
            self._async_ids.add(rid)
        try:
            self.send_raw(json.dumps({"id": rid, "op": "dns_answer", "query_id": query.get("query_id"),
                                      "status": status, "addresses": addrs}).encode())
        except (BrokenPipeError, OSError):
            pass

    def _read_exact(self, n: int) -> bytes:
        buf = bytearray()
        while len(buf) < n:
            chunk = self.proc.stdout.read(n - len(buf))
            if not chunk:
                return bytes(buf)
            buf += chunk
        return bytes(buf)

    def _read_frames(self) -> None:
        while True:
            header = self._read_exact(4)
            if len(header) < 4:
                self._frames.put(None)
                return
            (size,) = struct.unpack(">I", header)
            if size & 0x80000000:
                # A media frame: kind, flags, 8-byte pts in microseconds, then the sample.
                length = size & 0x7FFFFFFF
                body = self._read_exact(length)
                self.raw += header + body
                if len(body) < length or length < 10:
                    self._frames.put(HostError("truncated media frame"))
                    return
                (pts,) = struct.unpack(">Q", body[2:10])
                self.media.append({"kind": body[0], "flags": body[1], "pts": pts, "size": length - 10})
                continue
            if size > MAX_FRAME:
                self._frames.put(HostError(f"frame too large: {size}"))
                return
            body = self._read_exact(size)
            self.raw += header + body
            if len(body) < size:
                self._frames.put(HostError("truncated frame"))
                return
            try:
                frame = json.loads(body)
            except json.JSONDecodeError as exc:
                self._frames.put(HostError(f"bad JSON from host: {exc}"))
                return
            if frame.get("event") == "dns_query":
                threading.Thread(target=self._answer_dns, args=(frame,), daemon=True).start()
                continue
            with self._id_lock:
                if frame.get("id") in self._async_ids:
                    self._async_ids.discard(frame.get("id"))
                    if not frame.get("ok"):
                        self.dns_log.append({"answer_error": frame.get("error")})
                    continue
            self._frames.put(frame)

    def _read_stderr(self) -> None:
        for line in self.proc.stderr:
            self.stderr += line

    def send_raw(self, payload: bytes) -> None:
        with self._write_lock:
            self.proc.stdin.write(struct.pack(">I", len(payload)) + payload)
            self.proc.stdin.flush()

    def _next_frame(self, deadline: float):
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise TimeoutError
        frame = self._frames.get(timeout=remaining)
        if frame is None:
            raise HostError(f"host exited (code {self.proc.wait(timeout=5)})")
        if isinstance(frame, Exception):
            raise frame
        return frame

    def request(self, op: str, timeout: float = 30.0, **params) -> dict:
        rid = self._new_id()
        self.send_raw(json.dumps({"id": rid, "op": op, **params}).encode())
        deadline = time.monotonic() + timeout
        while True:
            try:
                frame = self._next_frame(deadline)
            except (TimeoutError, queue.Empty):
                raise TimeoutError(f"{op}: no reply within {timeout:.0f} s") from None
            if "event" in frame:
                self.events.append(frame)
                continue
            if frame.get("id") != rid:
                raise HostError(f"{op}: reply for another request: {frame}")
            return frame

    def reply_to_raw(self, payload: bytes, timeout: float = 10.0) -> dict:
        self.send_raw(payload)
        deadline = time.monotonic() + timeout
        while True:
            frame = self._next_frame(deadline)
            if "event" in frame:
                self.events.append(frame)
                continue
            return frame

    def wait_event(self, predicate, timeout: float = 5.0, since: int | None = None) -> dict | None:
        """Returns the first event (at index >= since) matching predicate, or None."""
        start = len(self.events) if since is None else since
        for e in self.events[start:]:
            if predicate(e):
                return e
        deadline = time.monotonic() + timeout
        while True:
            try:
                frame = self._next_frame(deadline)
            except (TimeoutError, queue.Empty):
                return None
            if "event" in frame:
                self.events.append(frame)
                if predicate(frame):
                    return frame

    def collect_events(self, seconds: float) -> None:
        deadline = time.monotonic() + seconds
        while True:
            try:
                frame = self._next_frame(deadline)
            except (TimeoutError, queue.Empty):
                return
            if "event" in frame:
                self.events.append(frame)

    def shutdown(self, timeout: float = 20.0) -> int:
        try:
            self.request("shutdown", timeout=timeout)
        except (HostError, TimeoutError, BrokenPipeError):
            pass
        try:
            return self.proc.wait(timeout=timeout)
        except subprocess.TimeoutExpired:
            self.proc.kill()
            return self.proc.wait()


def _decode_addr(hex_addr: str) -> str:
    ip_hex, port_hex = hex_addr.split(":")
    port = int(port_hex, 16)
    raw = bytes.fromhex(ip_hex)
    if len(raw) == 4:
        return f"{'.'.join(str(b) for b in raw[::-1])}:{port}"
    # IPv6: four 32-bit words, each little-endian.
    words = b"".join(raw[i:i + 4][::-1] for i in range(0, 16, 4))
    if words[:12] == b"\0" * 10 + b"\xff\xff":
        return f"{'.'.join(str(b) for b in words[12:])}:{port}"
    return f"[{words.hex(':', 2)}]:{port}"


class SocketWatcher:
    """Records TCP peers of a process tree from the outside.

    It never attaches to the process: the plugin is not traced or inspected.
    It reads the tree's socket inodes from /proc/<pid>/fd and matches them in
    the kernel's /proc/net/tcp and tcp6 tables every 20 ms.
    """

    def __init__(self, root_pid: int, interval: float = 0.02):
        self.root_pid = root_pid
        self.interval = interval
        self.peers: set[str] = set()
        self.connections: set[tuple[str, str]] = set()  # (local, peer)
        self.pids_seen: set[int] = {root_pid}
        self.peak_rss_kb = 0
        self._stop = threading.Event()
        self._thread = threading.Thread(target=self._run, daemon=True)

    def _read_rss(self) -> None:
        try:
            for line in Path(f"/proc/{self.root_pid}/status").read_text().splitlines():
                if line.startswith("VmHWM:"):
                    self.peak_rss_kb = max(self.peak_rss_kb, int(line.split()[1]))
        except (OSError, ValueError, IndexError):
            pass

    def start(self) -> "SocketWatcher":
        self._thread.start()
        return self

    def stop(self) -> None:
        self._stop.set()
        self._thread.join(timeout=5)

    def _tree(self) -> set[int]:
        parents: dict[int, int] = {}
        for entry in Path("/proc").iterdir():
            if not entry.name.isdigit():
                continue
            try:
                stat = (entry / "stat").read_text()
            except OSError:
                continue
            # The command name can contain spaces; the ppid follows the last ')'.
            fields = stat[stat.rfind(")") + 2:].split()
            parents[int(entry.name)] = int(fields[1])
        tree = {self.root_pid}
        grew = True
        while grew:
            grew = False
            for pid, ppid in parents.items():
                if ppid in tree and pid not in tree:
                    tree.add(pid)
                    grew = True
        return tree

    @staticmethod
    def _socket_inodes(tree: set[int]) -> set[str]:
        inodes = set()
        for pid in tree:
            try:
                fds = list(Path(f"/proc/{pid}/fd").iterdir())
            except OSError:
                continue
            for fd in fds:
                try:
                    target = os.readlink(fd)
                except OSError:
                    continue
                if target.startswith("socket:["):
                    inodes.add(target[8:-1])
        return inodes

    def _scan_sockets(self, tree: set[int]) -> None:
        inodes = self._socket_inodes(tree)
        if not inodes:
            return
        for table in ("/proc/net/tcp", "/proc/net/tcp6"):
            try:
                lines = Path(table).read_text().splitlines()[1:]
            except OSError:
                continue
            for line in lines:
                cols = line.split()
                if len(cols) > 9 and cols[9] in inodes and cols[2] != "00000000:0000" \
                        and not cols[2].startswith("0" * 32):
                    local, peer = _decode_addr(cols[1]), _decode_addr(cols[2])
                    self.peers.add(peer)
                    self.connections.add((local, peer))

    def _run(self) -> None:
        tree = {self.root_pid}
        last_tree_scan = 0.0
        while not self._stop.is_set():
            if time.monotonic() - last_tree_scan > 0.2:
                tree = self._tree()
                self.pids_seen |= tree
                self._read_rss()
                last_tree_scan = time.monotonic()
            self._scan_sockets(tree)
            self._stop.wait(self.interval)


class RemoteSocketWatcher:
    """SocketWatcher's device-side twin: runs tools/android/sockwatch.sh on
    the phone through adb. Like the local one, it only reads /proc."""

    def __init__(self, adb: list[str], script: str, pid: int):
        self.peers: set[str] = set()
        self.connections: set[tuple[str, str]] = set()
        self.pids_seen: set[int] = {pid}
        self.peak_rss_kb = 0
        self._proc = subprocess.Popen(adb + ["shell", "-T", "sh", script, str(pid)],
                                      stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True)
        self._thread = threading.Thread(target=self._read, daemon=True)
        self._thread.start()

    def _read(self) -> None:
        for line in self._proc.stdout:
            parts = line.split()
            if len(parts) == 3 and parts[0] == "tcp":
                local, peer = _decode_addr(parts[1]), _decode_addr(parts[2])
                self.peers.add(peer)
                self.connections.add((local, peer))
            elif len(parts) == 2 and parts[0] == "pid" and parts[1].isdigit():
                self.pids_seen.add(int(parts[1]))
            elif len(parts) == 2 and parts[0] == "rss" and parts[1].isdigit():
                self.peak_rss_kb = max(self.peak_rss_kb, int(parts[1]))

    def stop(self) -> None:
        self._proc.terminate()
        try:
            self._proc.wait(timeout=10)
        except subprocess.TimeoutExpired:
            self._proc.kill()
        self._thread.join(timeout=5)


class LocalTarget:
    """Paths and processes on this machine."""

    name = "local"

    def sha256(self, path: str) -> str:
        return sha256(Path(path))

    def mkdirs(self, *paths: str) -> None:
        for p in paths:
            Path(p).mkdir(parents=True, exist_ok=True)

    def list_files(self, folder: str) -> list[str]:
        root = Path(folder)
        return sorted(f"{p.relative_to(root)} ({p.stat().st_size} B)"
                      for p in root.rglob("*") if p.is_file())

    def watcher(self, host: Host, pid: int):
        return SocketWatcher(host.proc.pid).start()


class AdbTarget:
    """Paths and processes on an Android device, reached with adb."""

    def __init__(self, adb_path: str, serial: str, watch_script: str):
        self.adb = [adb_path, "-s", serial]
        self.watch_script = watch_script
        self.name = f"adb:{serial}"

    def shell(self, command: str) -> str:
        return subprocess.run(self.adb + ["shell", command], capture_output=True, text=True,
                              timeout=60, check=True).stdout

    def sha256(self, path: str) -> str:
        return self.shell(f"sha256sum {shlex.quote(path)}").split()[0]

    def mkdirs(self, *paths: str) -> None:
        self.shell("mkdir -p " + " ".join(shlex.quote(p) for p in paths))

    def list_files(self, folder: str) -> list[str]:
        out = self.shell(f"cd {shlex.quote(folder)} && find . -type f -exec stat -c '%n %s' {{}} +")
        files = []
        for line in out.splitlines():
            name, _, size = line.rpartition(" ")
            if name:
                files.append(f"{name.removeprefix('./')} ({size} B)")
        return sorted(files)

    def watcher(self, host: Host, pid: int):
        # The guest's getpid() is the emulator's pid on the device.
        return RemoteSocketWatcher(self.adb, self.watch_script, pid)


def host_argv(host: str, runner: str | None) -> list[str]:
    return (shlex.split(runner) if runner else []) + [host]


def check(condition: bool, message: str) -> None:
    if not condition:
        raise AssertionError(message)


# --------------------------------------------------------------------------
# selftest: protocol rules, against the fake plugin
# --------------------------------------------------------------------------

def selftest(args: argparse.Namespace) -> int:
    with tempfile.TemporaryDirectory(prefix="plugin-host-selftest-") as tmp:
        tmp_path = Path(tmp)
        for sub in ("config", "log", "cert"):
            (tmp_path / sub).mkdir()
        call_log = tmp_path / "calls.log"
        env = dict(os.environ, FAKE_PLUGIN_CALL_LOG=str(call_log), FAKE_PLUGIN_NSS=args.nss)

        def fake_resolver(name: str) -> tuple[str, list[str]]:
            if name == "fake.example.test":
                return "ok", ["192.0.2.1", "2001:db8::1"]
            if name == "missing.example.test":
                return "notfound", []
            return "tryagain", []

        host = Host(host_argv(args.host, args.runner), env=env, resolver=fake_resolver)
        try:
            hello = host.request("hello")
            check(hello.get("ok") is True and hello.get("protocol") == 0, f"hello: {hello}")
            check(isinstance(hello.get("ca_bundle"), str) and hello["ca_bundle"].startswith("/"),
                  f"plugin-host must point SSL_CERT_FILE at a CA bundle: {hello}")

            early = host.request("start")
            check(early.get("ok") is False and early.get("error") == "not_initialized",
                  f"start before init must fail: {early}")

            loaded = host.request("load", plugin_path=args.fake)
            check(loaded.get("ok") is True, f"load: {loaded}")
            check(loaded.get("version") == "02.03.00.99", f"version: {loaded}")
            check(loaded.get("missing") == [], f"missing exports: {loaded}")

            again = host.request("load", plugin_path=args.fake)
            check(again.get("error") == "already_loaded", f"second load: {again}")

            init_common = dict(
                config_dir=str(tmp_path / "config"),
                log_dir=str(tmp_path / "log"),
                cert_dir=str(tmp_path / "cert"),
                cert_file="slicer_base64.cer",
                country_code="US",
            )
            refused = host.request("init", headers={"X-BBL-Client-Name": "BambuStudio"}, **init_common)
            check(refused.get("ok") is False and refused.get("error") == "dishonest_client_name",
                  f"BambuStudio header must be refused: {refused}")
            refused2 = host.request("init", headers={"User-Agent": "bambustudio/2"}, **init_common)
            check(refused2.get("error") == "dishonest_client_name",
                  f"any header claiming BambuStudio must be refused: {refused2}")
            check(not call_log.exists() or "create_agent" not in call_log.read_text(),
                  "a refused init must not create an agent")

            bad_dir = host.request("init", **dict(init_common, config_dir=str(tmp_path / "nope")))
            check(bad_dir.get("error") == "bad_request", f"missing dir must be refused: {bad_dir}")

            init = host.request("init", headers={"X-BBL-Client-Name": "OrcaHandy"}, **init_common)
            check(init.get("ok") is True, f"init: {init}")
            check(all(step.get("rc") == 0 for step in init.get("steps", [])), f"init steps: {init}")

            again = host.request("init", **init_common)
            check(again.get("error") == "already_initialized", f"second init: {again}")

            started = host.request("start")
            check(started.get("ok") is True and started.get("rc") == 0, f"start: {started}")

            cert = host.request("update_cert")
            check(cert.get("ok") is True and cert.get("rc") == 0, f"update_cert: {cert}")
            host.collect_events(1.0)

            stale = host.request("dns_answer", query_id=999, status="ok", addresses=[])
            check(stale.get("error") == "unknown_query", f"answer to an unknown query: {stale}")
            bad_answer = host.request("dns_answer", query_id=1, status="ok", addresses=["nope"])
            check(bad_answer.get("error") == "bad_request", f"a non-IP answer must be refused: {bad_answer}")

            # ---- G4: login, printers, status, certificate, signed no-op
            dev = "FAKESERIAL0001"
            status = host.request("user_status")
            check(status.get("ok") is True and status.get("logged_in") is False, f"user_status before login: {status}")
            early = host.request("bind_list")
            check(early.get("error") == "not_logged_in", f"bind_list before login: {early}")
            bad_ticket = host.request("login_ticket", ticket="BADTICKET")
            check(bad_ticket.get("error") == "token_failed" and bad_ticket.get("detail") == "http 400",
                  f"bad ticket: {bad_ticket}")
            weird = host.request("login_ticket", ticket="a b")
            check(weird.get("error") == "bad_request", f"a ticket with spaces must be refused: {weird}")
            no_token = host.request("login_user_info", data={"user": {}})
            check(no_token.get("error") == "bad_request", f"login_user_info without a token: {no_token}")
            login = host.request("login_ticket", ticket="GOODTICKET")
            check(login.get("ok") is True and login.get("logged_in") is True and login.get("token_http") == 200
                  and login.get("profile_http") == 200, f"login_ticket: {login}")
            status = host.request("user_status")
            check(status.get("logged_in") is True and status.get("nickname") == "fake-user"
                  and status.get("avatar") == "https://example.test/avatar/fake-user.png", f"user_status: {status}")

            mark = len(host.events)
            connected = host.request("connect_server")
            check(connected.get("ok") is True and connected.get("rc") == 0, f"connect_server: {connected}")
            check(host.wait_event(lambda e: e.get("event") == "server_connected", since=mark) is not None,
                  "no server_connected after connect_server")

            printers = host.request("bind_list")
            check(printers.get("devices") == [{"dev_id": dev, "name": "Fake P2S", "model": "N7", "product": "P2S",
                                               "print_status": "IDLE", "online": True}], f"bind_list: {printers}")

            # The print history for the stats: only the fields they use cross back.
            tasks = host.request("user_tasks", limit=5)
            check(tasks.get("ok") is True and tasks.get("total") == 2, f"user_tasks: {tasks}")
            hits = tasks.get("hits", [])
            check([h.get("title") or h.get("designTitle") for h in hits] == ["Fake Benchy", "Fake Clip"], f"user_tasks hits: {hits}")
            check(hits[0].get("amsDetailMapping") == [{"filamentType": "PLA", "targetFilamentType": "PETG", "sourceColor": "00AE42FF",
                                                       "targetColor": "1A1A1AFF", "weight": 14.5, "ams": 0}]
                  and hits[0].get("status") == 2 and hits[1].get("id") == "102", f"user_tasks fields: {hits}")
            check("SECRET-PROFILE" not in json.dumps(tasks) and "GFL99" not in json.dumps(tasks),
                  "user_tasks must pass on only what the stats use")
            # MakerWorld signed in for the app's page of it: a whole address, the ticket inside, nothing else.
            mw = host.request("makerworld_sign_in", lang="fr")
            check(mw.get("ok") is True and mw.get("url") == "https://makerworld.com/api/sign-in/ticket?to=https%3A%2F%2Fmakerworld.com%2Ffr"
                  "&ticket=FAKETICKET0123&from=orcahandy", f"makerworld_sign_in: {mw}")
            odd = host.request("makerworld_sign_in", lang="../x")
            check(odd.get("ok") is True and "%2Fen&" in odd.get("url", ""), f"makerworld_sign_in with an odd language: {odd}")
            too_many = host.request("user_tasks", limit=500)
            check(too_many.get("error") == "bad_request", f"user_tasks limit 500 must be refused: {too_many}")

            unknown_state = host.request("bed_heater_off", dev_id=dev)
            check(unknown_state.get("error") == "status_unknown", f"bed_heater_off before status: {unknown_state}")
            bad_dev = host.request("subscribe", dev_id="../x")
            check(bad_dev.get("error") == "bad_request", f"subscribe with a bad dev_id: {bad_dev}")

            mark = len(host.events)
            sub = host.request("subscribe", dev_id=dev)
            check(sub.get("ok") is True and all(s["rc"] == 0 for s in sub["steps"]), f"subscribe: {sub}")
            check(host.wait_event(lambda e: e.get("event") == "printer_connected", since=mark) is not None,
                  "no printer_connected after subscribe")

            mark = len(host.events)
            push = host.request("request_status", dev_id=dev)
            check(push.get("ok") is True and push.get("rc") == 0 and push.get("sequence_id"), f"request_status: {push}")
            state = host.wait_event(lambda e: e.get("event") == "status", since=mark)
            check(state is not None and state.get("gcode_state") == "IDLE" and state.get("bed_target_temper") == 0
                  and state.get("dev_id") == dev and "ipcam" not in state, f"status event: {state}")

            mark = len(host.events)
            cert_install = host.request("install_device_cert", dev_id=dev)
            check(cert_install.get("ok") is True, f"install_device_cert: {cert_install}")
            sec = host.wait_event(lambda e: e.get("event") == "security", since=mark)
            check(sec is not None and sec.get("command") == "app_cert_install" and sec.get("result") == "SUCCESS"
                  and set(sec) <= {"event", "dev_id", "command", "result", "reason", "sequence_id"},
                  f"security event: {sec}")
            # The plugin's plain-word confirmation for that printer, passed on as a notice.
            notice = host.wait_event(lambda e: e.get("event") == "plugin_notice", since=mark)
            check(notice is not None and notice.get("notice") == "device_cert_installed" and notice.get("dev_id") == dev,
                  f"device_cert_installed notice: {notice}")

            mark = len(host.events)
            off = host.request("bed_heater_off", dev_id=dev)
            check(off.get("ok") is True and off.get("rc") == 0 and off.get("sequence_id"), f"bed_heater_off: {off}")
            result = host.wait_event(lambda e: e.get("event") == "command_result", since=mark)
            check(result is not None and result.get("command") == "gcode_line"
                  and str(result.get("result")).lower() == "success"
                  and result.get("sequence_id") == off["sequence_id"], f"command_result: {result}")

            # The status event carries an allow-listed report for the app's parser.
            report = state.get("report", {})
            check(report.get("gcode_state") == "IDLE" and report.get("fun") == "3EC1AFFF9CFF"
                  and report.get("device") == {"bed": {"info": {"temp": 24}}, "airduct": {
                      "modeCur": 0, "subMode": -1, "modeList": [{"modeId": 0, "ctrl": [16, 32, 160], "off": []}],
                      "parts": [{"id": 16, "func": 1, "state": 40, "range": 6553600},
                                {"id": 32, "func": 2, "state": 0, "range": 6553600},
                                {"id": 160, "func": 10, "state": 0, "range": 6553600}]}}
                  and report.get("aux_part_fan") is True
                  and report.get("lights_report") == [{"node": "chamber_light", "mode": "off"}]
                  and report.get("cooling_fan_speed") == "15" and report.get("spd_lvl") == 2
                  and report.get("msg") == 0 and report.get("home_flag") == -1063209
                  and report.get("hms") == [{"attr": 201327360, "code": 131073}]
                  and report.get("upgrade_state") == {"new_version_state": 1, "ota_new_version_number": "01.03.00.00"}
                  and report.get("ipcam") == {"liveview": {"local": "rtsps", "remote": "tutk"}, "tutk_server": "enable",
                                              "ipcam_record": "enable"},
                  f"status report: {report}")
            # Filament: the AMS, its trays and the external spool, allow-listed field by field.
            check(report.get("cfg") == "489205FDA19" and report.get("hw_switch_state") == 2 and report.get("ams_status") == 0
                  and report.get("ams") == {
                      "ams": [{"id": "0", "info": "10001003", "humidity": "2", "humidity_raw": "40", "temp": "24.2", "dry_time": 0,
                               "dry_setting": {"dry_duration": -1, "dry_temperature": -1},
                               "tray": [{"id": "0", "tray_type": "PLA", "tray_sub_brands": "PLA Basic", "tray_info_idx": "GFA00",
                                         "tray_color": "FFFFFFFF", "cols": ["FFFFFFFF"], "remain": 75, "nozzle_temp_min": "190",
                                         "nozzle_temp_max": "230", "tag_uid": "1A2B3C4D00000100",
                                         "tray_uuid": "0123456789ABCDEF0123456789ABCDEF", "tray_weight": "1000",
                                         "drying_temp": "55", "drying_time": "8", "ctype": 2}]}],
                      "tray_now": "255", "tray_exist_bits": "f", "insert_flag": True, "power_on_flag": False}
                  and report.get("vir_slot") == [{"id": "255", "tray_type": "", "tray_color": "FFFFFF00", "remain": 0,
                                                  "tag_uid": "0000000000000000"}],
                  f"filament report: {report.get('ams')} {report.get('vir_slot')}")

            # Typed printer commands, signed by the plugin, confirmed by the printer's echo.
            for cmd, extra in [("pause", {}), ("resume", {}), ("stop", {}),
                               ("set_nozzle_temperature", {"celsius": 200}), ("set_bed_temperature", {"celsius": 60})]:
                mark = len(host.events)
                sent = host.request("printer_command", dev_id=dev, command=cmd, **extra)
                check(sent.get("ok") is True and sent.get("rc") == 0 and sent.get("sequence_id"), f"{cmd}: {sent}")
                echo = host.wait_event(lambda e, seq=sent["sequence_id"]: e.get("event") == "command_result"
                                       and e.get("sequence_id") == seq, since=mark)
                want = "gcode_line" if cmd.endswith("temperature") else cmd
                check(echo is not None and echo.get("command") == want, f"{cmd} echo: {echo}")
            for bad_args in [dict(command="set_bed_temperature", celsius=500),
                             dict(command="set_nozzle_temperature", celsius=20.5),
                             dict(command="set_nozzle_temperature")]:
                refused = host.request("printer_command", dev_id=dev, **bad_args)
                check(refused.get("error") == "bad_request", f"{bad_args} must be refused: {refused}")
            # Fans and the speed preset, signed like the rest; out of range is refused here too.
            for extra, want in [({"command": "set_fan", "fan_id": 2, "percent": 60}, "gcode_line"),
                                ({"command": "set_fan", "fan_id": 10, "percent": 60, "airduct": True}, "set_fan"),
                                ({"command": "set_speed", "level": 3}, "print_speed")]:
                mark = len(host.events)
                sent = host.request("printer_command", dev_id=dev, **extra)
                check(sent.get("ok") is True and sent.get("sequence_id"), f"{extra}: {sent}")
                echo = host.wait_event(lambda e, seq=sent["sequence_id"]: e.get("event") == "command_result"
                                       and e.get("sequence_id") == seq, since=mark)
                check(echo is not None and echo.get("command") == want, f"{extra} echo: {echo}")
            for bad_args in [dict(command="set_fan", fan="part", percent=10), dict(command="set_fan", fan_id=1, percent=101),
                             dict(command="set_fan", fan_id=1.5, percent=10), dict(command="set_fan", fan_id=-1, percent=10),
                             dict(command="set_fan", fan_id=1, percent=10, airduct="yes"),
                             dict(command="set_speed", level=5)]:
                refused = host.request("printer_command", dev_id=dev, **bad_args)
                check(refused.get("error") == "bad_request", f"{bad_args} must be refused: {refused}")
            # Moving, as Bambu Studio sends it: the printer's own xyz_ctrl and back_to_center (its fun
            # flags have bits 38 and 32), the extruder as G-code (no new-format report). Bounds and the
            # printer's state are checked here too.
            for extra, want in [({"command": "move", "axis": "Z", "millimetres": -10}, "xyz_ctrl"),
                                ({"command": "home"}, "back_to_center"),
                                ({"command": "extrude", "millimetres": -10}, "gcode_line"),
                                # The printer's calibrations (Studio's command_start_calibration): bed levelling,
                                # vibration and motor noise (the fake's fun has bit 10).
                                ({"command": "calibrate", "option": 14}, "calibration")]:
                mark = len(host.events)
                sent = host.request("printer_command", dev_id=dev, **extra)
                check(sent.get("ok") is True and sent.get("sequence_id"), f"{extra}: {sent}")
                echo = host.wait_event(lambda e, seq=sent["sequence_id"]: e.get("event") == "command_result"
                                       and e.get("sequence_id") == seq, since=mark)
                check(echo is not None and echo.get("command") == want, f"{extra} echo: {echo}")
            # Print from storage (a file already on the printer), as Bambu Studio's file browser does:
            # the plugin's start_sdcard_print, on its own thread, then a done event with its return code.
            mark = len(host.events)
            started = host.request("start_sdcard_print", dev_id=dev, path="/sdcard/Benchy.gcode.3mf", plate=2,
                                   ams_mapping="[0,-1]", ams_mapping2='[{"ams_id":0,"slot_id":0}]', use_ams=True,
                                   bed_leveling=True, flow_cali=False, timelapse=True, task_name="Benchy")
            check(started.get("ok") is True and started.get("started") is True, f"start_sdcard_print: {started}")
            done = host.wait_event(lambda e: e.get("event") == "sdcard_print_done", since=mark, timeout=10)
            check(done is not None and done.get("rc") == 0 and done.get("dev_id") == dev, f"sdcard_print_done: {done}")
            stage = host.wait_event(lambda e: e.get("event") == "sdcard_print_status", since=mark)
            check(stage is not None and stage.get("message") == "creating", f"sdcard_print_status: {stage}")
            for bad_args in [dict(path="/sdcard/bad\nname.3mf"), dict(), dict(path="/sdcard/a.3mf", plate=0)]:
                refused = host.request("start_sdcard_print", dev_id=dev, **bad_args)
                check(refused.get("error") == "bad_request", f"{bad_args} must be refused: {refused}")
            # Printing a sliced file from the phone away from home: the plugin's start_print through Bambu Cloud.
            mark = len(host.events)
            started = host.request("start_cloud_print", dev_id=dev, file="/data/user/0/dev.skye.orcahandy/files/Benchy.gcode.3mf",
                                   plate=1, ams_mapping="[0]", use_ams=True, bed_leveling=True, timelapse=False,
                                   task_name="Benchy", origin_profile_id=2810853, origin_model_id="US2bb73b106683e5")
            check(started.get("ok") is True and started.get("started") is True, f"start_cloud_print: {started}")
            done = host.wait_event(lambda e: e.get("event") == "cloud_print_done", since=mark, timeout=10)
            check(done is not None and done.get("rc") == 0 and done.get("dev_id") == dev, f"cloud_print_done: {done}")
            stage = host.wait_event(lambda e: e.get("event") == "cloud_print_status", since=mark)
            check(stage is not None and stage.get("message") == "uploading", f"cloud_print_status: {stage}")
            for bad_args in [dict(file="Benchy.gcode.3mf"), dict(), dict(file="/data/a.3mf", plate=0), dict(file="/data/bad\nname.3mf")]:
                refused = host.request("start_cloud_print", dev_id=dev, **bad_args)
                check(refused.get("error") == "bad_request", f"{bad_args} must be refused: {refused}")
            for bad_args in [dict(command="move", axis="E", millimetres=1), dict(command="move", axis="X", millimetres=50),
                             dict(command="move", axis="X", millimetres=0.5), dict(command="move", millimetres=1),
                             dict(command="move", axis="X", millimetres="10"), dict(command="extrude", millimetres=1),
                             dict(command="extrude"), dict(command="calibrate", option=0), dict(command="calibrate", option=1),
                             dict(command="calibrate", option=16), dict(command="calibrate")]:
                refused = host.request("printer_command", dev_id=dev, **bad_args)
                check(refused.get("error") == "bad_request", f"{bad_args} must be refused: {refused}")
            unknown_printer = host.request("printer_command", dev_id="OTHER0002", command="home")
            check(unknown_printer.get("error") == "status_unknown", f"nothing moves before a report: {unknown_printer}")
            # A move held up past its send-by time is never sent (and adds no send_message line).
            expired = host.request("printer_command", dev_id=dev, command="move", axis="X", millimetres=1,
                                   send_before_ms=int(time.time() * 1000) - 1)
            check(expired.get("error") == "expired", f"a late move must not be sent: {expired}")
            in_time = host.request("printer_command", dev_id=dev, command="home", send_before_ms=int(time.time() * 1000) + 60_000)
            check(in_time.get("ok") is True and in_time.get("sequence_id"), f"a move in time is sent: {in_time}")
            bad_deadline = host.request("printer_command", dev_id=dev, command="home", send_before_ms="soon")
            check(bad_deadline.get("error") == "bad_request", f"send_before_ms must be a number: {bad_deadline}")

            # The printer's own video recording: ipcam_record_set under "camera"; no on is refused.
            mark = len(host.events)
            rec = host.request("printer_command", dev_id=dev, command="set_video_recording", on=False)
            check(rec.get("ok") is True and rec.get("sequence_id"), f"set_video_recording: {rec}")
            # Answered under "camera" with no result, as a P2S does: it still comes back as the command's answer.
            echo = host.wait_event(lambda e, seq=rec["sequence_id"]: e.get("event") == "command_result"
                                   and e.get("sequence_id") == seq, since=mark)
            check(echo is not None and echo.get("command") == "ipcam_record_set" and "result" not in echo,
                  f"set_video_recording echo: {echo}")
            refused_rec = host.request("printer_command", dev_id=dev, command="set_video_recording")
            check(refused_rec.get("error") == "bad_request", f"set_video_recording without on must be refused: {refused_rec}")

            # Cooling or heating: set_airduct with the printer's mode id; no mode is refused.
            duct = host.request("printer_command", dev_id=dev, command="set_airduct", mode=1)
            check(duct.get("ok") is True and duct.get("sequence_id"), f"set_airduct: {duct}")
            refused_duct = host.request("printer_command", dev_id=dev, command="set_airduct")
            check(refused_duct.get("error") == "bad_request", f"set_airduct without mode must be refused: {refused_duct}")

            # The chamber light: a signed ledctrl under "system", echoed there.
            mark = len(host.events)
            light = host.request("printer_command", dev_id=dev, command="set_light", on=True)
            check(light.get("ok") is True and light.get("sequence_id"), f"set_light: {light}")
            echo = host.wait_event(lambda e, seq=light["sequence_id"]: e.get("event") == "command_result"
                                   and e.get("sequence_id") == seq, since=mark)
            check(echo is not None and echo.get("command") == "ledctrl", f"set_light echo: {echo}")
            refused = host.request("printer_command", dev_id=dev, command="set_light")
            check(refused.get("error") == "bad_request", f"set_light without on must be refused: {refused}")

            # Filament and AMS: typed, bounded, built as Bambu Studio builds them; the printer's refusal
            # (errno, soft_temp) comes back in the command_result.
            for extra, want in [({"command": "load_filament", "ams_id": 0, "slot_id": 1, "curr_temp": 210, "tar_temp": 220}, "ams_change_filament"),
                                ({"command": "unload_filament", "ams_id": 0}, "ams_change_filament"),
                                ({"command": "set_slot_filament", "ams_id": 255, "slot_id": 0, "filament_id": "GFL99", "setting_id": "GFSL99",
                                  "tray_type": "PLA", "color": "FF0000FF", "nozzle_min": 190, "nozzle_max": 230}, "ams_filament_setting"),
                                ({"command": "set_slot_filament", "ams_id": 0, "slot_id": 2, "filament_id": "", "setting_id": "",
                                  "tray_type": "", "color": "FFFFFF00", "nozzle_min": 0, "nozzle_max": 0}, "ams_filament_setting"),
                                ({"command": "read_slot_rfid", "ams_id": 0, "slot_id": 2}, "ams_get_rfid"),
                                ({"command": "read_slot_rfid", "ams_id": 1, "slot_id": 2, "legacy": True}, "gcode_line"),
                                ({"command": "start_drying", "ams_id": 0, "celsius": 55, "hours": 8, "filament_type": "PLA",
                                  "cooling_celsius": 45}, "ams_filament_drying"),
                                ({"command": "stop_drying", "ams_id": 0}, "ams_filament_drying"),
                                ({"command": "set_ams_user_setting", "read_on_insert": True, "read_on_startup": False,
                                  "estimate_remain": True}, "ams_user_setting"),
                                ({"command": "set_auto_refill", "on": True}, "print_option")]:
                mark = len(host.events)
                sent = host.request("printer_command", dev_id=dev, **extra)
                check(sent.get("ok") is True and sent.get("sequence_id"), f"{extra}: {sent}")
                echo = host.wait_event(lambda e, seq=sent["sequence_id"]: e.get("event") == "command_result"
                                       and e.get("sequence_id") == seq, since=mark)
                check(echo is not None and echo.get("command") == want and "errno" not in echo, f"{extra} echo: {echo}")
            mark = len(host.events)
            warm = host.request("printer_command", dev_id=dev, command="load_filament", ams_id=0, slot_id=3, curr_temp=-1, tar_temp=-1)
            echo = host.wait_event(lambda e, seq=warm.get("sequence_id"): e.get("event") == "command_result"
                                   and e.get("sequence_id") == seq, since=mark)
            check(echo is not None and echo.get("errno") == -2 and echo.get("soft_temp") == 45, f"refused load echo: {echo}")
            # Loads and unloads are sent once, like moves: one held up past its send-by time never goes out.
            late_load = host.request("printer_command", dev_id=dev, command="load_filament", ams_id=0, slot_id=1, curr_temp=210,
                                     tar_temp=220, send_before_ms=int(time.time() * 1000) - 1)
            check(late_load.get("error") == "expired", f"a late load must not be sent: {late_load}")
            late_unload = host.request("printer_command", dev_id=dev, command="unload_filament", ams_id=0, send_before_ms="soon")
            check(late_unload.get("error") == "bad_request", f"send_before_ms must be a number on unloads too: {late_unload}")
            for bad_args in [dict(command="load_filament", ams_id=4, slot_id=0, curr_temp=-1, tar_temp=-1),
                             dict(command="load_filament", ams_id=128, slot_id=1, curr_temp=-1, tar_temp=-1),
                             dict(command="load_filament", ams_id=0, slot_id=0, curr_temp=400, tar_temp=-1),
                             dict(command="load_filament", ams_id=0, slot_id=0),
                             dict(command="unload_filament", ams_id=7),
                             dict(command="set_slot_filament", ams_id=0, slot_id=0, filament_id="GFL99", setting_id="", tray_type="PLA",
                                  color="red", nozzle_min=190, nozzle_max=230),
                             dict(command="set_slot_filament", ams_id=0, slot_id=0, filament_id="GFL99", setting_id="", tray_type="PLA",
                                  color="FF0000FF", nozzle_min=240, nozzle_max=200),
                             dict(command="set_slot_filament", ams_id=0, slot_id=0, filament_id="GFL99", setting_id="",
                                  tray_type="PLA;rm", color="FF0000FF", nozzle_min=190, nozzle_max=230),
                             dict(command="set_slot_filament", ams_id=0, slot_id=0, filament_id="GF\"L", setting_id="",
                                  tray_type="PLA", color="FF0000FF", nozzle_min=190, nozzle_max=230),
                             dict(command="read_slot_rfid", ams_id=255, slot_id=0),
                             dict(command="start_drying", ams_id=0, celsius=95, hours=8, filament_type="PLA", cooling_celsius=45),
                             dict(command="start_drying", ams_id=0, celsius=55, hours=0, filament_type="PLA", cooling_celsius=45),
                             dict(command="stop_drying", ams_id=255),
                             dict(command="set_ams_user_setting", read_on_insert=True),
                             dict(command="set_auto_refill", on="yes")]:
                refused = host.request("printer_command", dev_id=dev, **bad_args)
                check(refused.get("error") == "bad_request", f"{bad_args} must be refused: {refused}")

            # The local network: the plugin's own session to the printer (its address and access code),
            # and the same signed commands through it, answered there.
            mark = len(host.events)
            opened = host.request("local_connect", dev_id=dev, ip="192.0.2.7", access_code="SECRETCODE1")
            check(opened.get("ok") is True and opened.get("rc") == 0, f"local_connect: {opened}")
            up = host.wait_event(lambda e: e.get("event") == "local_connect", since=mark)
            check(up is not None and up.get("status") == 0 and up.get("dev_id") == dev and set(up) == {"event", "dev_id", "status"},
                  f"local_connect event: {up}")
            mark = len(host.events)
            local = host.request("printer_command", dev_id=dev, command="set_light", on=False, via="local")
            check(local.get("ok") is True and local.get("sequence_id"), f"set_light via local: {local}")
            echo = host.wait_event(lambda e, seq=local["sequence_id"]: e.get("event") == "command_result"
                                   and e.get("sequence_id") == seq, since=mark)
            check(echo is not None and echo.get("command") == "ledctrl", f"local set_light echo: {echo}")
            for bad_args in [dict(ip="192.0.2.7 ; rm", access_code="abc"), dict(ip="192.0.2.7", access_code="has space"),
                             dict(ip="192.0.2.7"), dict(access_code="abc")]:
                refused = host.request("local_connect", dev_id=dev, **bad_args)
                check(refused.get("error") == "bad_request", f"local_connect {bad_args} must be refused: {refused}")
            refused = host.request("printer_command", dev_id=dev, command="pause", via="carrier pigeon")
            check(refused.get("error") == "bad_request", f"an unknown via must be refused: {refused}")
            closed = host.request("local_disconnect")
            check(closed.get("ok") is True and closed.get("rc") == 0, f"local_disconnect: {closed}")
            unknown_cmd = host.request("printer_command", dev_id=dev, command="home_axes")
            check(unknown_cmd.get("error") == "unknown_command", f"unknown command: {unknown_cmd}")

            renamed = host.request("rename_printer", dev_id=dev, name="Workshop P2S")
            check(renamed.get("ok") is True and renamed.get("rc") == 0, f"rename_printer: {renamed}")
            for bad_name in ["", "x" * 65, "line\nbreak"]:
                refused = host.request("rename_printer", dev_id=dev, name=bad_name)
                check(refused.get("error") == "bad_request", f"rename to {bad_name!r} must be refused: {refused}")

            # Firmware versions: only the ota module's version comes back, never serial numbers.
            mark = len(host.events)
            asked = host.request("request_version", dev_id=dev)
            check(asked.get("ok") is True, f"request_version: {asked}")
            version = host.wait_event(lambda e: e.get("event") == "version", since=mark)
            check(version is not None and version.get("ota") == "01.02.00.00" and version.get("dev_id") == dev,
                  f"version event: {version}")

            # The remote camera: Bambu's camera library (a stand-in here) streams the address
            # the plugin got from the cloud; the address and the library's logs stay inside.
            camera_dir = tmp_path / "camera"
            camera_dir.mkdir()
            fake_source = str(Path(args.fake).resolve().with_name("libfake_bambu_source.so"))
            early_cam = host.request("camera_start", dev_id=dev, dev_ver="01.02.00.00", protocol="tutk",
                                     client_id="testclient", client_ver="1.1")
            check(early_cam.get("error") == "camera_not_loaded", f"camera_start before camera_load: {early_cam}")
            loaded = host.request("camera_load", library_path=fake_source, work_dir=str(camera_dir))
            check(loaded.get("ok") is True, f"camera_load: {loaded}")
            bad_proto = host.request("camera_start", dev_id=dev, dev_ver="01.02.00.00", protocol="ftp",
                                     client_id="testclient", client_ver="1.1")
            check(bad_proto.get("error") == "bad_request", f"camera_start with a bad protocol: {bad_proto}")
            mark = len(host.events)
            media_before = len(host.media)
            cam = host.request("camera_start", dev_id=dev, dev_ver="01.02.00.00", protocol="tutk",
                               client_id="testclient", client_ver="1.1")
            check(cam.get("ok") is True and cam.get("protocol") == "tutk", f"camera_start: {cam}")
            started = host.wait_event(lambda e: e.get("event") == "camera_started", since=mark)
            check(started is not None and started.get("width") == 1920 and started.get("format_type") == 1,
                  f"camera_started: {started}")
            ended = host.wait_event(lambda e: e.get("event") == "camera_stopped", since=mark)
            check(ended is not None and ended.get("reason") == "ended", f"camera_stopped: {ended}")
            frames = host.media[media_before:]
            check(len(frames) == 5 and frames[0]["flags"] == 1 and frames[1]["flags"] == 0
                  and [f["pts"] for f in frames] == [0, 33333, 66666, 99999, 133333]
                  and all(f["kind"] == 1 and f["size"] == 9 for f in frames), f"media frames: {frames}")
            refused_cam = host.request("camera_start", dev_id="OTHER0002", dev_ver="01.02.00.00", protocol="tutk",
                                       client_id="testclient", client_ver="1.1")
            check(refused_cam.get("error") == "camera_refused" and refused_cam.get("code") == 1
                  and refused_cam.get("reason") == "The device cannot handle more conversations ",
                  f"a refused camera address, with Bambu's words: {refused_cam}")
            # The opt-in: the camera address request alone goes out under Bambu Studio's name.
            bad_flag = host.request("camera_start", dev_id=dev, dev_ver="01.02.00.00", protocol="tutk",
                                    client_id="testclient", client_ver="1.1", studio_identity="yes")
            check(bad_flag.get("error") == "bad_request", f"studio_identity must be a bool: {bad_flag}")
            mark = len(host.events)
            studio_cam = host.request("camera_start", dev_id=dev, dev_ver="01.02.00.00", protocol="tutk",
                                      client_id="testclient", client_ver="1.1", studio_identity=True)
            check(studio_cam.get("ok") is True and studio_cam.get("protocol") == "tutk",
                  f"camera_start with studio_identity: {studio_cam}")
            host.wait_event(lambda e: e.get("event") == "camera_stopped", since=mark)
            stop_cam = host.request("camera_stop")
            check(stop_cam.get("ok") is True, f"camera_stop: {stop_cam}")
            # The address-only check: Bambu's answer, and no camera started.
            mark = len(host.events)
            checked = host.request("camera_check", dev_id=dev, dev_ver="01.02.00.00", studio_identity=True)
            check(checked.get("ok") is True and checked.get("protocol") == "tutk" and "url" not in checked,
                  f"camera_check: {checked}")
            refused_check = host.request("camera_check", dev_id="OTHER0002", dev_ver="01.02.00.00")
            check(refused_check.get("error") == "camera_refused" and refused_check.get("code") == 1,
                  f"camera_check refused: {refused_check}")
            check(host.wait_event(lambda e: e.get("event") == "camera_started", since=mark, timeout=1.0) is None,
                  "camera_check started no camera")

            # The printer's files through Bambu's tunnel (20 Dec): its control stream, requests out, answers back as
            # media frames of kind 2.
            early = host.request("files_send", message='{"cmdtype":1,"sequence":7,"req":{}}')
            check(early.get("error") == "files_not_started", f"files_send before files_start: {early}")
            mark = len(host.events)
            media_before = len(host.media)
            files = host.request("files_start", dev_id=dev, dev_ver="01.02.00.00", client_id="testclient", client_ver="1.1")
            check(files.get("ok") is True, f"files_start: {files}")
            check(host.wait_event(lambda e: e.get("event") == "files_started", since=mark) is not None, "files_started")
            not_json = host.request("files_send", message="LIST")
            check(not_json.get("error") == "bad_request", f"files_send of no JSON: {not_json}")
            sent = host.request("files_send", message='{"cmdtype":1,"sequence":7,"req":{"type":"timelapse"}}')
            check(sent.get("ok") is True, f"files_send: {sent}")
            reply = '{"result":0,"sequence":7,"reply":{"cmdtype":1}}\n\nDATA'
            deadline = time.time() + 5
            while time.time() < deadline and len(host.media) == media_before:
                time.sleep(0.05)
            answers = host.media[media_before:]
            check(len(answers) == 1 and answers[0]["kind"] == 2 and answers[0]["size"] == len(reply), f"files answer: {answers}")
            refused_files = host.request("files_start", dev_id="OTHER0002", dev_ver="01.02.00.00", client_id="testclient", client_ver="1.1")
            check(refused_files.get("error") == "camera_refused" and refused_files.get("code") == 1, f"files_start refused: {refused_files}")
            stop_files = host.request("files_stop")
            check(stop_files.get("ok") is True, f"files_stop: {stop_files}")

            # Signing out: the plugin revokes and forgets the session; signed ops stop.
            out = host.request("logout")
            check(out.get("ok") is True and out.get("logged_in") is False, f"logout: {out}")
            after = host.request("printer_command", dev_id=dev, command="pause")
            check(after.get("error") == "not_logged_in", f"printer_command after logout: {after}")

            unknown = host.request("send_raw_mqtt", topic="x")
            check(unknown.get("error") == "unknown_op", f"unknown op: {unknown}")
            bad = host.reply_to_raw(b"{not json")
            check(bad.get("ok") is False and bad.get("error") == "bad_json", f"bad json: {bad}")

            code = host.shutdown()
            check(code == 0, f"exit code {code}")

            kinds = [e.get("event") for e in host.events]
            check("server_connected" in kinds, f"no server_connected event: {host.events}")
            http = [e for e in host.events if e.get("event") == "http_error"]
            check(len(http) == 1 and http[0].get("code") == 418
                  and http[0].get("body_bytes") == len("SECRET-BODY-MUST-NOT-LEAK"),
                  f"http_error event: {http}")
            # Tokens, access codes, certificates, camera URLs, HTTP bodies: none
            # of the planted secrets may reach the protocol stream or stderr.
            check(b"SECRET" not in host.raw, "a secret leaked onto the protocol stream")
            check(b"SECRET" not in host.stderr, "a secret leaked onto stderr")
            check(b"fake plugin noise on stdout" in host.stderr,
                  "plugin stdout must be redirected to stderr")

            calls = call_log.read_text().splitlines()
            expected = [
                "get_version",
                f"create_agent {tmp_path / 'log'}",
                f"set_config_dir {tmp_path / 'config'}",
                "init_log",
                f"set_cert_file {tmp_path / 'cert'} slicer_base64.cer",
                "set_on_server_connected_fn",
                "set_on_http_error_fn",
                "set_get_country_code_fn US",
                "set_on_printer_connected_fn",
                "set_on_subscribe_failure_fn",
                "set_on_message_fn",
                "set_on_local_connect_fn",
                "set_on_local_message_fn",
                "set_country_code US",
                "track_enable false",
                "track_remove_files",
                "header X-BBL-Client-Name=OrcaHandy",
                "start",
                "update_cert",
                "nss4 fake.example.test status=1 192.0.2.1 2001:db8::1",
                "nss3 fake.example.test AF_INET status=1 192.0.2.1",
                "nss4 missing.example.test status=0 herrno=1",
                "get_my_token",
                "get_my_token",
                "get_my_profile token_ok=1",
                "change_user ok=1",
                "connect_server",
                "get_user_print_info",
                "get_user_tasks offset=0 limit=5 dev=",
                "request_bind_ticket",
                "request_bind_ticket",
                "set_user_selected_machine FAKESERIAL0001",
                "add_subscribe 1 FAKESERIAL0001",
                "start_subscribe app",
                'send_message FAKESERIAL0001 qos=0 flag=0 {"pushing":{"command":"pushall","push_target":1,"sequence_id":"',
                "install_device_cert FAKESERIAL0001 lan_only=0",
                'send_message FAKESERIAL0001 qos=0 flag=0 {"print":{"command":"gcode_line","param":"M140 S0\\n","sequence_id":"',
                'send_message FAKESERIAL0001 qos=1 flag=0 {"print":{"command":"pause","param":"","sequence_id":"',
                'send_message FAKESERIAL0001 qos=1 flag=0 {"print":{"command":"resume","param":"","sequence_id":"',
                'send_message FAKESERIAL0001 qos=1 flag=0 {"print":{"command":"stop","param":"","sequence_id":"',
                'send_message FAKESERIAL0001 qos=0 flag=0 {"print":{"command":"gcode_line","param":"M104 S200\\n","sequence_id":"',
                'send_message FAKESERIAL0001 qos=0 flag=0 {"print":{"command":"gcode_line","param":"M140 S60\\n","sequence_id":"',
                'send_message FAKESERIAL0001 qos=0 flag=0 {"print":{"command":"gcode_line","param":"M106 P2 S153\\n","sequence_id":"',
                'send_message FAKESERIAL0001 qos=0 flag=0 {"print":{"command":"set_fan","fan_index":10,"sequence_id":"',
                'send_message FAKESERIAL0001 qos=0 flag=0 {"print":{"command":"print_speed","param":"3","sequence_id":"',
                'send_message FAKESERIAL0001 qos=0 flag=0 {"print":{"axis":"Z","command":"xyz_ctrl","dir":-1,"mode":1,"sequence_id":"',
                'send_message FAKESERIAL0001 qos=0 flag=0 {"print":{"command":"back_to_center","sequence_id":"',
                'send_message FAKESERIAL0001 qos=0 flag=0 {"print":{"command":"gcode_line","param":"M83 \\nG0 E-10.0 F900\\n","sequence_id":"',
                'send_message FAKESERIAL0001 qos=0 flag=0 {"print":{"command":"calibration","option":14,"sequence_id":"',
                'start_sdcard_print dev=FAKESERIAL0001 dst=/sdcard/Benchy.gcode.3mf plate=2 type=from_sdcard_view conn=cloud task=Benchy ams=[0,-1] ams2=[{"ams_id":0,"slot_id":0}] use_ams=1 level=1 flow=0 auto_level=1 auto_flow=0 timelapse=1 bed=auto',
                'start_print dev=FAKESERIAL0001 file=/data/user/0/dev.skye.orcahandy/files/Benchy.gcode.3mf config=/data/user/0/dev.skye.orcahandy/files/Benchy.gcode.3mf plate=1 type=from_normal conn=cloud task=Benchy preset=Benchy_plate_1 profile=2810853 model=US2bb73b106683e5 ams=[0] use_ams=1 level=1 auto_level=1 auto_flow=0 timelapse=0 bed=auto',
                'send_message FAKESERIAL0001 qos=0 flag=0 {"print":{"command":"back_to_center","sequence_id":"',
                'send_message FAKESERIAL0001 qos=0 flag=0 {"camera":{"command":"ipcam_record_set","control":"disable","sequence_id":"',
                'send_message FAKESERIAL0001 qos=0 flag=0 {"print":{"command":"set_airduct","modeId":1,"sequence_id":"',
                'send_message FAKESERIAL0001 qos=0 flag=0 {"system":{"command":"ledctrl","interval_time":0,"led_mode":"on",'
                '"led_node":"chamber_light","led_off_time":500,"led_on_time":500,"loop_times":0,"sequence_id":"',
                'send_message FAKESERIAL0001 qos=0 flag=0 {"print":{"ams_id":0,"command":"ams_change_filament","curr_temp":210,"sequence_id":"',
                'send_message FAKESERIAL0001 qos=0 flag=0 {"print":{"ams_id":0,"command":"ams_change_filament","curr_temp":210,"sequence_id":"',
                'send_message FAKESERIAL0001 qos=0 flag=0 {"print":{"ams_id":255,"command":"ams_filament_setting","nozzle_temp_max":230,'
                '"nozzle_temp_min":190,"sequence_id":"',
                'send_message FAKESERIAL0001 qos=0 flag=0 {"print":{"ams_id":0,"command":"ams_filament_setting","nozzle_temp_max":0,'
                '"nozzle_temp_min":0,"sequence_id":"',
                'send_message FAKESERIAL0001 qos=0 flag=0 {"print":{"ams_id":0,"command":"ams_get_rfid","mode":0,"sequence_id":"',
                'send_message FAKESERIAL0001 qos=0 flag=0 {"print":{"command":"gcode_line","param":"M620 R6 \\n","sequence_id":"',
                'send_message FAKESERIAL0001 qos=0 flag=0 {"print":{"ams_id":0,"close_power_conflict":false,"command":"ams_filament_drying",'
                '"cooling_temp":45,"duration":8,"filament":"PLA","humidity":0,"mode":1,"rotate_tray":false,"sequence_id":"',
                'send_message FAKESERIAL0001 qos=0 flag=0 {"print":{"ams_id":0,"close_power_conflict":false,"command":"ams_filament_drying",'
                '"cooling_temp":0,"duration":0,"filament":"","humidity":0,"mode":0,"rotate_tray":false,"sequence_id":"',
                'send_message FAKESERIAL0001 qos=0 flag=0 {"print":{"ams_id":-1,"calibrate_remain_flag":true,"command":"ams_user_setting",'
                '"sequence_id":"',
                'send_message FAKESERIAL0001 qos=0 flag=0 {"print":{"auto_switch_filament":true,"command":"print_option","sequence_id":"',
                'send_message FAKESERIAL0001 qos=0 flag=0 {"print":{"ams_id":0,"command":"ams_change_filament","curr_temp":-1,"sequence_id":"',
                "connect_printer FAKESERIAL0001 192.0.2.7 user=bblp ssl=1 code_ok=1",
                'send_message_to_printer FAKESERIAL0001 qos=0 flag=0 {"system":{"command":"ledctrl","interval_time":0,"led_mode":"off",',
                "disconnect_printer",
                "modify_printer_name FAKESERIAL0001 Workshop P2S",
                'send_message FAKESERIAL0001 qos=0 flag=0 {"info":{"command":"get_version","sequence_id":"',
                'get_camera_url FAKESERIAL0001|01.02.00.00|"tutk"',
                "get_version",  # the stream address carries the plugin's version (net_ver)
                'get_camera_url OTHER0002|01.02.00.00|"tutk"',
                # opt-in camera request: Bambu Studio's set (the honest one-header map plus
                # the replaced and added keys), the request, then the honest headers again
                "get_version",  # the Bambu Studio version sent is the plugin's own
                "header X-BBL-Client-Name=BambuStudio",
                "header X-BBL-Client-Type=slicer",
                "header X-BBL-Client-Version=02.03.00.99",
                "header X-BBL-OS-Type=linux",
                "header X-BBL-OS-Version=6.8.0",
                'get_camera_url FAKESERIAL0001|01.02.00.00|"tutk"',
                "header X-BBL-Client-Name=OrcaHandy",
                "get_version",
                # camera_check: the address alone, under Studio's name, then refused for another printer.
                "get_version",
                "header X-BBL-Client-Name=BambuStudio",
                "header X-BBL-Client-Type=slicer",
                "header X-BBL-Client-Version=02.03.00.99",
                "header X-BBL-OS-Type=linux",
                "header X-BBL-OS-Version=6.8.0",
                'get_camera_url FAKESERIAL0001|01.02.00.00|"tutk"',
                "header X-BBL-Client-Name=OrcaHandy",
                'get_camera_url OTHER0002|01.02.00.00|"tutk"',
                # The printer's files through Bambu's tunnel (20 Dec): the camera's address, then a refused one.
                'get_camera_url FAKESERIAL0001|01.02.00.00|"tutk"',
                "get_version",
                'get_camera_url OTHER0002|01.02.00.00|"tutk"',
                "user_logout request=1",
            ]
            check([d.get("name") for d in host.dns_log] == ["fake.example.test", "fake.example.test",
                                                           "missing.example.test"],
                  f"dns queries: {host.dns_log}")
            # send_message lines end with a fresh sequence id, so they are
            # compared by prefix; every other line must match exactly.
            matches = len(calls) == len(expected) and all(
                got.startswith(want) if want.startswith("send_message") else got == want
                for got, want in zip(calls, expected))
            check(matches, "call order:\n  got      " + "\n           ".join(calls)
                  + "\n  expected " + "\n           ".join(expected))
        except BaseException:
            host.proc.kill()
            sys.stderr.write(host.stderr.decode(errors="replace"))
            raise
    selftest_studio_identity(args)
    where = f" under {args.runner}" if args.runner else ""
    print(f"plugin-host selftest{where}: OK")
    return 0


def selftest_studio_identity(args: argparse.Namespace) -> None:
    """The cloud camera opt-in from the start: init's studio_identity gives the plugin Bambu
    Studio's fixed header set for its whole run (Bambu's plugin reads its headers once)."""
    with tempfile.TemporaryDirectory(prefix="plugin-host-studio-") as tmp:
        tmp_path = Path(tmp)
        for sub in ("config", "log", "cert"):
            (tmp_path / sub).mkdir()
        call_log = tmp_path / "calls.log"
        env = dict(os.environ, FAKE_PLUGIN_CALL_LOG=str(call_log), FAKE_PLUGIN_NSS=args.nss)
        host = Host(host_argv(args.host, args.runner), env=env, resolver=lambda name: ("tryagain", []))
        try:
            check(host.request("load", plugin_path=args.fake).get("ok") is True, "load")
            init_common = dict(config_dir=str(tmp_path / "config"), log_dir=str(tmp_path / "log"),
                               cert_dir=str(tmp_path / "cert"), cert_file="slicer_base64.cer", country_code="US")
            bad = host.request("init", headers={"X-BBL-Client-Name": "OrcaHandy"}, studio_identity="yes", **init_common)
            check(bad.get("error") == "bad_request", f"studio_identity must be a bool: {bad}")
            # Asking for the name through the headers stays refused; only the flag gives it.
            refused = host.request("init", headers={"X-BBL-Client-Name": "BambuStudio"}, studio_identity=True, **init_common)
            check(refused.get("error") == "dishonest_client_name", f"Studio headers stay refused: {refused}")
            init = host.request("init", headers={"X-BBL-Client-Name": "OrcaHandy"}, studio_identity=True, **init_common)
            check(init.get("ok") is True, f"init with studio_identity: {init}")
            headers = [line for line in call_log.read_text().splitlines() if line.startswith("header ")]
            check(headers == ["header X-BBL-Client-Name=BambuStudio", "header X-BBL-Client-Type=slicer",
                              "header X-BBL-Client-Version=02.03.00.99", "header X-BBL-OS-Type=linux",
                              "header X-BBL-OS-Version=6.8.0"],
                  f"Bambu Studio's set from the start, and nothing of the app's name: {headers}")
            check(host.shutdown() == 0, "exit code")
        except BaseException:
            host.proc.kill()
            sys.stderr.write(host.stderr.decode(errors="replace"))
            raise


# --------------------------------------------------------------------------
# g0: the real plugin, read-only startup only
# --------------------------------------------------------------------------

def sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def g0(args: argparse.Namespace) -> int:
    if args.adb:
        target = AdbTarget(args.adb_path, args.adb, args.watch_script)
        plugin, work, cert_dir = args.plugin, args.work.rstrip("/"), args.cert_dir
    else:
        target = LocalTarget()
        plugin = str(Path(args.plugin).resolve())
        work = str(Path(args.work).resolve())
        cert_dir = str(Path(args.cert_dir).resolve())
    config_dir, log_dir = f"{work}/config", f"{work}/log"
    target.mkdirs(config_dir, log_dir)
    before = target.sha256(plugin)
    result: dict = {
        "gate": "G2" if args.adb else ("G1" if args.runner else "G0"),
        "target": target.name,
        "runner": args.runner or "native",
        "plugin": plugin.rsplit("/", 1)[-1],
        "plugin_sha256": before,
        "steps": [],
    }
    host = Host(host_argv(args.host, args.runner))
    watcher = None
    ok = True

    def step(name: str, op: str, timeout: float, **params) -> dict | None:
        nonlocal ok
        started = time.monotonic()
        try:
            reply = host.request(op, timeout=timeout, **params)
        except (HostError, TimeoutError, BrokenPipeError) as exc:
            reply = {"ok": False, "error": type(exc).__name__, "detail": str(exc)}
        reply = {k: v for k, v in reply.items() if k != "id"}
        result["steps"].append({"step": name, "seconds": round(time.monotonic() - started, 3), **reply})
        if not reply.get("ok"):
            ok = False
            return None
        return reply

    init_params = dict(config_dir=config_dir, log_dir=log_dir, cert_dir=cert_dir,
                       cert_file="slicer_base64.cer", country_code=args.country)
    if args.headers_json:
        init_params["headers"] = json.loads(args.headers_json)
    result["headers_sent"] = sorted(init_params.get("headers", {}))

    hello = step("hello", "hello", args.timeout)
    if hello:
        watcher = target.watcher(host, int(hello.get("pid", 0)))
    if hello \
            and step("load", "load", args.timeout, plugin_path=plugin) \
            and step("init", "init", args.timeout, **init_params) \
            and step("start", "start", args.timeout):
        started_at = time.monotonic()
        host.collect_events(args.pause_after_start)
        # Optionally retry until the plugin is ready (rc 0), to measure how
        # long start-up takes. Each attempt is recorded.
        attempts = []
        while True:
            reply = step("update_cert", "update_cert", args.timeout)
            attempts.append({"after_start_s": round(time.monotonic() - started_at, 2),
                             "rc": reply.get("rc") if reply else None})
            if reply is None or reply.get("rc") == 0 \
                    or time.monotonic() - started_at >= args.retry_update_cert:
                break
            result["steps"].pop()  # keep only the last attempt in the step list
            host.collect_events(1.0)
        result["update_cert_attempts"] = attempts
        host.collect_events(args.settle)

    # Every call must have returned 0, not merely replied.
    for s in result["steps"]:
        if s.get("rc", 0) != 0 or any(sub.get("rc", 0) != 0 for sub in s.get("steps", [])):
            ok = False

    result["events"] = host.events
    if watcher is not None:
        watcher.stop()
        result["tcp_peers"] = sorted(watcher.peers)
        result["tcp_connections_443"] = len([c for c in watcher.connections if c[1].endswith(":443")])
        result["processes_seen"] = len(watcher.pids_seen)
        result["peak_rss_kb"] = watcher.peak_rss_kb
    result["exit_code"] = host.shutdown()
    result["plugin_unchanged"] = target.sha256(plugin) == before
    # File names and sizes only: these folders can hold certificates and the
    # plugin's own state, so their contents are never printed.
    result["config_files"] = target.list_files(config_dir)
    result["log_files"] = target.list_files(log_dir)
    result["host_stderr_lines"] = len(host.stderr.splitlines())
    result["dns_queries"] = host.dns_log
    result["passed"] = ok and result["plugin_unchanged"]
    print(json.dumps(result, indent=2))
    if args.stderr_file:
        Path(args.stderr_file).write_bytes(bytes(host.stderr))
    elif not args.adb:
        Path(work, "stderr.txt").write_bytes(bytes(host.stderr))
    return 0 if result["passed"] else 1


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="cmd", required=True)

    p = sub.add_parser("selftest")
    p.add_argument("--host", required=True)
    p.add_argument("--fake", required=True)
    p.add_argument("--nss", required=True, help="built libnss_orcahost.so.2")
    p.add_argument("--runner")
    p.set_defaults(func=selftest)

    p = sub.add_parser("g0")
    p.add_argument("--host", required=True)
    p.add_argument("--plugin", required=True)
    p.add_argument("--cert-dir", required=True)
    p.add_argument("--work", required=True, help="folder for the plugin's config and logs")
    p.add_argument("--country", default="US")
    p.add_argument("--runner")
    p.add_argument("--timeout", type=float, default=120.0)
    p.add_argument("--settle", type=float, default=10.0,
                   help="seconds to keep listening for callbacks after update_cert")
    p.add_argument("--pause-after-start", type=float, default=0.0,
                   help="seconds to wait between start and update_cert")
    p.add_argument("--retry-update-cert", type=float, default=0.0,
                   help="keep retrying update_cert once a second for up to this many "
                        "seconds after start, until it returns 0")
    p.add_argument("--headers-json",
                   help="JSON object of extra HTTP headers for the plugin; never BambuStudio")
    p.add_argument("--adb", metavar="SERIAL",
                   help="the plugin, certificates and work folder are on this Android device; "
                        "--runner must start plugin-host there (gate G2)")
    p.add_argument("--adb-path", default=str(Path.home() / "Android/Sdk/platform-tools/adb"))
    p.add_argument("--watch-script", default="/data/local/tmp/orca-g2/sockwatch.sh",
                   help="device path of tools/android/sockwatch.sh (with --adb)")
    p.add_argument("--stderr-file", help="where to save plugin-host's stderr on this machine")
    p.set_defaults(func=g0)

    args = parser.parse_args()
    return args.func(args)


if __name__ == "__main__":
    sys.exit(main())
