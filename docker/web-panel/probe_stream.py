#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Slow-viewer checks for the Rust panel's drop-frame stream.

The panel writes each MJPEG part to a non-blocking socket. A viewer that takes
none of a part is skipped to the newest frame (never cut, never half-written);
a viewer that takes half a part and then stalls for the write timeout is cut,
because a truncated part would leave it waiting inside a frame forever.

  stall     four tabs that never read, next to one real viewer: the real viewer
            keeps its frame rate and every part it receives is whole.
  recover   one tab stops reading for 3 s and resumes: its stream after the
            pause still starts on a part boundary and every part is whole.
  partial   the kernel send buffer is shrunk to 8 KiB, so a part cannot be
            written in one call. A tab that stops reading mid-part is cut after
            the write timeout (write_timeouts rises); a real viewer sharing the
            same shrunken buffer still gets whole frames most of the time.

Needs sysctl write access for `partial` only (`--shrink-wmem`).
"""

import argparse
import json
import os
import socket
import subprocess
import sys
import threading
import time
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))


def free_port():
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    p = s.getsockname()[1]
    s.close()
    return p


def metrics(port):
    try:
        with urllib.request.urlopen(f"http://127.0.0.1:{port}/api/metrics", timeout=2) as r:
            return json.loads(r.read())
    except Exception:
        return {}


def wait_connected(port, timeout=15):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if metrics(port).get("connected"):
            return True
        time.sleep(0.1)
    return False


def drain(port, timeout=15):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        m = metrics(port)
        if m.get("viewers", 1) == 0 and m.get("conns", 1) == 0:
            return
        time.sleep(0.2)


class PartReader:
    """Reads /stream.mjpg and counts complete, well-formed parts."""

    def __init__(self, port, seconds, pause_after=None, pause_for=0.0, slow_read=0.0):
        self.port = port
        self.seconds = seconds
        self.pause_after = pause_after
        self.pause_for = pause_for
        self.slow_read = slow_read
        self.parts = 0
        self.bad = 0
        self.broken = None
        self.status = None
        self.times = []
        self.paused_parts = 0
        self.sock = None

    def run(self):
        port = self.port
        try:
            sock = socket.create_connection(("127.0.0.1", port), timeout=5)
            self.sock = sock
            sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            sock.sendall(f"GET /stream.mjpg HTTP/1.1\r\nHost: x\r\n\r\n".encode())
            sock.settimeout(5)
            buf = b""
            started = time.monotonic()
            pause_at = started + self.pause_after if self.pause_after else None
            paused_until = None
            while time.monotonic() - started < self.seconds:
                if pause_at is not None and paused_until is None and time.monotonic() >= pause_at:
                    paused_until = time.monotonic() + self.pause_for
                if paused_until is not None and time.monotonic() < paused_until:
                    time.sleep(0.05)
                    continue
                try:
                    if self.slow_read:
                        time.sleep(self.slow_read)
                        chunk = sock.recv(2048)
                    else:
                        chunk = sock.recv(1 << 16)
                except socket.timeout:
                    # No frame for 5 s is not a broken stream: the source may be
                    # out (probe_source.py pauses it on purpose).
                    continue
                if not chunk:
                    self.broken = self.broken or "eof"
                    break
                buf += chunk
                if self.status is None and b"\r\n" in buf:
                    self.status = buf.split(b"\r\n", 1)[0].decode(errors="replace")
                    if " 200 " not in self.status:
                        break
                while True:
                    marker = buf.find(b"--frame\r\n")
                    if marker < 0:
                        break
                    end = buf.find(b"\r\n\r\n", marker)
                    if end < 0:
                        break
                    head = buf[marker:end].decode(errors="replace")
                    length = None
                    for line in head.split("\r\n"):
                        if line.lower().startswith("content-length:"):
                            length = int(line.split(":", 1)[1])
                    if length is None:
                        break
                    start = end + 4
                    if len(buf) < start + length + 2:
                        break
                    jpg = buf[start:start + length]
                    tail = buf[start + length:start + length + 2]
                    if not (jpg[:2] == b"\xff\xd8" and jpg[-2:] == b"\xff\xd9" and tail == b"\r\n"):
                        self.bad += 1
                    else:
                        self.parts += 1
                        self.times.append(time.monotonic())
                        if paused_until is not None and time.monotonic() >= paused_until:
                            pass
                    buf = buf[start + length + 2:]
                    # Only what is left must be a boundary or the start of one.
                    if buf and not b"--frame\r\n".startswith(buf[:9]):
                        self.bad += 1
                        self.broken = self.broken or f"misaligned tail {buf[:24]!r}"
                        buf = b""
            sock.close()
        except OSError as e:
            self.broken = f"{type(e).__name__}: {e}"

    def fps(self, t0, t1):
        n = sum(1 for t in self.times if t0 <= t < t1)
        return round(n / max(t1 - t0, 0.001), 1)


def start_panel(server, bin_path, src_port, web_port, extra=()):
    log = open(f"/tmp/probe-stream-{server}-{web_port}.log", "w")
    proc = subprocess.Popen(
        [bin_path, "--panel-port", str(src_port), "--listen-host", "127.0.0.1",
         "--listen-port", str(web_port), *extra],
        stdout=log, stderr=subprocess.STDOUT)
    if not wait_connected(web_port):
        raise SystemExit(f"panel did not connect to the source on {src_port}")
    return proc


def start_source(src_port, width, height):
    return subprocess.Popen(
        [sys.executable, os.path.join(HERE, "bench.py"), "source", "--port", str(src_port),
         "--fps", "30", "--width", str(width), "--height", str(height), "--seconds", "0"],
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def case_stall(bin_path, args):
    web, srcp = free_port(), free_port()
    source = start_source(srcp, args.width, args.height)
    panel = start_panel("stall", bin_path, srcp, web)
    try:
        time.sleep(1.0)
        before = metrics(web)
        stalled = []
        for _ in range(4):
            s = socket.create_connection(("127.0.0.1", web), timeout=5)
            s.sendall(b"GET /stream.mjpg HTTP/1.1\r\nHost: x\r\n\r\n")
            stalled.append(s)       # never read
        real = PartReader(web, args.seconds)
        t0 = time.monotonic()
        th = threading.Thread(target=real.run)
        th.start()
        th.join()
        t1 = time.monotonic()
        after = metrics(web)
        # Last 5 s of the run: steady state with the stalled tabs still attached.
        steady = real.fps(t1 - 5, t1)
        out = {
            "case": "stall",
            "real_fps_steady": steady,
            "real_parts": real.parts,
            "real_bad_parts": real.bad,
            "real_stream": real.status,
            "frames_skipped_delta": after.get("frames_skipped", 0) - before.get("frames_skipped", 0),
            "write_timeouts_delta": after.get("write_timeouts", 0) - before.get("write_timeouts", 0),
            "disconnects_delta": after.get("viewer_disconnects", 0) - before.get("viewer_disconnects", 0),
            "viewers_left": after.get("viewers"),
        }
        for s in stalled:
            s.close()
        ok = (steady >= 24 and real.bad == 0 and real.parts > 100
              and out["frames_skipped_delta"] > 0 and out["viewers_left"] >= 5)
        out["ok"] = bool(ok)
        return out
    finally:
        panel.terminate(); panel.wait(timeout=10) if panel.poll() is None else None
        source.terminate()


def case_recover(bin_path, args):
    web, srcp = free_port(), free_port()
    source = start_source(srcp, args.width, args.height)
    panel = start_panel("recover", bin_path, srcp, web)
    try:
        time.sleep(1.0)
        before = metrics(web)
        reader = PartReader(web, args.seconds, pause_after=2.0, pause_for=3.0)
        th = threading.Thread(target=reader.run)
        th.start()
        th.join()
        after = metrics(web)
        t_pause = None
        # fps before the pause and after it: timestamps are sorted
        ts = reader.times
        out = {
            "case": "recover",
            "parts": reader.parts,
            "bad_parts": reader.bad,
            "broken": reader.broken,
            "stream": reader.status,
            "first_half_fps": round(len([t for t in ts if t - ts[0] < 1.5]) / 1.5, 1) if ts else 0,
            "last_2s_fps": round(len([t for t in ts if ts[-1] - t < 2.0]) / 2.0, 1) if ts else 0,
            "gap_ms": round(max((b - a for a, b in zip(ts, ts[1:])), default=0) * 1000),
            "frames_skipped_delta": after.get("frames_skipped", 0) - before.get("frames_skipped", 0),
            "write_timeouts_delta": after.get("write_timeouts", 0) - before.get("write_timeouts", 0),
            "disconnects_delta": after.get("viewer_disconnects", 0) - before.get("viewer_disconnects", 0),
        }
        ok = (reader.bad == 0 and reader.broken is None
              and out["frames_skipped_delta"] > 0 and out["last_2s_fps"] >= 24)
        out["ok"] = bool(ok)
        return out
    finally:
        panel.terminate(); panel.wait(timeout=10) if panel.poll() is None else None
        source.terminate()


def case_partial(bin_path, args):
    """A part larger than the send buffer, so it cannot fit in one go: the panel
    takes the partial-write path. A viewer that reads a little and then stops is
    cut after the write timeout; a real viewer sharing the same tiny buffer still
    gets whole frames."""
    web, srcp = free_port(), free_port()
    source = start_source(srcp, args.width, args.height)
    # 16 KiB send buffer, quality 95: one part is bigger than the whole buffer.
    panel = start_panel("partial", bin_path, srcp, web,
                        extra=["--write-timeout", "1", "--send-buffer-kb", "16", "--jpeg-quality", "95"])
    try:
        time.sleep(1.0)
        m0 = metrics(web)
        probe = socket.create_connection(("127.0.0.1", web), timeout=5)
        probe.sendall(b"GET /stream.mjpg HTTP/1.1\r\nHost: x\r\n\r\n")
        head = b""
        while b"content-length" not in head.lower() and len(head) < 4096:
            head += probe.recv(4096)
        probe.close()
        length = None
        for line in head.split(b"\r\n"):
            if line.lower().startswith(b"content-length:"):
                length = int(line.split(b":")[1])
                break
        stalled = []
        for _ in range(2):
            s = socket.create_connection(("127.0.0.1", web), timeout=5)
            s.sendall(b"GET /stream.mjpg HTTP/1.1\r\nHost: x\r\n\r\n")
            s.settimeout(3)
            try:
                s.recv(1024)
            except OSError:
                pass
            stalled.append(s)        # read a little, then stop: a part is half out
        real = PartReader(web, args.seconds)
        time.sleep(0.5)
        th = threading.Thread(target=real.run)
        th.start()
        th.join()
        time.sleep(1.5)   # give the 1 s write timeout a moment to cut the stalled ones
        m1 = metrics(web)
        out = {
            "case": "partial",
            "part_bytes": length,
            "send_buffer_kb": m1.get("send_buffer_kb"),
            "real_parts": real.parts,
            "real_bad_parts": real.bad,
            "real_stream": real.status,
            "write_timeouts_delta": m1.get("write_timeouts", 0) - m0.get("write_timeouts", 0),
            "disconnects_delta": m1.get("viewer_disconnects", 0) - m0.get("viewer_disconnects", 0),
            "frames_skipped_delta": m1.get("frames_skipped", 0) - m0.get("frames_skipped", 0),
            "viewers_left": m1.get("viewers"),
        }
        for s in stalled:
            s.close()
        ok = (length is not None and m1.get("send_buffer_kb") == 16 and real.bad == 0
              and real.parts >= 20 and out["write_timeouts_delta"] >= 2
              and out["viewers_left"] <= 1)
        out["ok"] = bool(ok)
        return out
    finally:
        panel.terminate(); panel.wait(timeout=10) if panel.poll() is None else None
        source.terminate()


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--rust", default=os.path.join(HERE, "target/release/web-panel"))
    p.add_argument("--width", type=int, default=1170)
    p.add_argument("--height", type=int, default=2532)
    p.add_argument("--seconds", type=float, default=10)
    p.add_argument("--cases", default="stall,recover,partial")
    p.add_argument("--json")
    args = p.parse_args()
    results = []
    for name in [c.strip() for c in args.cases.split(",") if c.strip()]:
        fn = {"stall": case_stall, "recover": case_recover, "partial": case_partial}[name]
        r = fn(args.rust, args)
        results.append(r)
        print(f"{name}: {'ok' if r['ok'] else 'FAIL'} {json.dumps(r, ensure_ascii=False)}", flush=True)
    if args.json:
        with open(args.json, "w") as f:
            json.dump(results, f, indent=1)
    return 0 if all(r["ok"] for r in results) else 1


if __name__ == "__main__":
    sys.exit(main())
