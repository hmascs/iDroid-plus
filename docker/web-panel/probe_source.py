#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Panel-link self-healing: the panel must survive its source going away.

A fake kernel link is started in this process so the test can do what a real
kernel does when it crashes, restarts or wedges:

  gap      the link is closed and not listening for 3 s, then comes back.
  half     a 16-byte FRAME header is sent, then 1000 bytes of the payload, then
           silence: a half record on the wire. The panel's read timeout must end
           the session and reconnect.
  outage   the link is closed and not listening for 10 s: longer than the write
           timeout, so viewers must stay attached and simply get no new frames,
           then recover.

One real viewer stays connected through all of it; every phase reports its frame
rate, and every part it receives is checked to be whole.
"""

import argparse
import json
import os
import socket
import struct
import subprocess
import sys
import threading
import time

from probe_stream import PartReader, free_port, metrics, wait_connected

FRAME = 0x42464449


class FakeSource:
    """The kernel side of the panel link, with a switch for the failure modes."""

    def __init__(self, port, width, height, fps=30.0):
        self.port = port
        self.fps = fps
        self.paused = False
        self.half = False
        self.stop = False
        self.conn = None
        self.accepted = 0
        w, h = width, height
        frame = bytearray(w * h * 4)
        for y in range(h):
            row = y * w * 4
            for x in range(w):
                i = row + x * 4
                frame[i] = (x * 255) // w
                frame[i + 1] = (y * 255) // h
                frame[i + 2] = ((x + y) * 255) // (w + h)
                frame[i + 3] = 255
        self.header = struct.pack("<IIII", FRAME, w, h, 0)
        self.frame = bytes(frame)
        threading.Thread(target=self._run, daemon=True).start()

    def _listen(self):
        srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        srv.bind(("127.0.0.1", self.port))
        srv.listen(4)
        srv.settimeout(0.2)
        return srv

    def _run(self):
        srv = None
        while not self.stop:
            if self.paused:
                if srv is not None:
                    try:
                        srv.close()
                    except OSError:
                        pass
                    srv = None
                time.sleep(0.05)
                continue
            if srv is None:
                srv = self._listen()
            try:
                conn, _ = srv.accept()
            except socket.timeout:
                continue
            except OSError:
                srv = None
                continue
            self.accepted += 1
            self._serve(conn)

    def _serve(self, conn):
        self.conn = conn
        try:
            conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            sent = 0
            started = time.monotonic()
            while not self.stop and not self.paused and self.conn is conn:
                if self.half:
                    # A record that never finishes: header claims a full frame,
                    # 1000 bytes follow, then the link is silent but open.
                    self.half = False
                    conn.sendall(self.header)
                    conn.sendall(self.frame[:1000])
                    conn.settimeout(0.5)
                    while self.conn is conn and not self.stop:
                        try:
                            if not conn.recv(16):
                                break
                        except socket.timeout:
                            continue
                        except OSError:
                            break
                    break
                conn.sendall(self.header)
                conn.sendall(self.frame)
                sent += 1
                due = started + sent / self.fps
                now = time.monotonic()
                if due > now:
                    time.sleep(due - now)
        except OSError:
            pass
        finally:
            try:
                conn.close()
            except OSError:
                pass
            if self.conn is conn:
                self.conn = None

    def close_link(self):
        """Drop the current connection (the listener keeps accepting)."""
        c = self.conn
        if c is not None:
            try:
                c.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
            try:
                c.close()
            except OSError:
                pass

    def go_down(self):
        self.paused = True
        self.close_link()


def wait_for(port, pred, timeout):
    """Poll /api/metrics until pred(m) holds; returns the seconds it took or None."""
    t0 = time.monotonic()
    deadline = t0 + timeout
    while time.monotonic() < deadline:
        m = metrics(port)
        if m and pred(m):
            return round(time.monotonic() - t0, 2)
        time.sleep(0.1)
    return None


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--rust", default=os.path.join(os.path.dirname(os.path.abspath(__file__)),
                                                  "target/release/web-panel"))
    p.add_argument("--width", type=int, default=640)
    p.add_argument("--height", type=int, default=1400)
    p.add_argument("--source-timeout", type=float, default=2)
    p.add_argument("--gap", type=float, default=3)
    p.add_argument("--outage", type=float, default=10)
    p.add_argument("--seconds", type=float, default=40)
    p.add_argument("--json")
    args = p.parse_args()

    srcp, web = free_port(), free_port()
    src = FakeSource(srcp, args.width, args.height)
    log = open(f"/tmp/probe-source-{web}.log", "w")
    panel = subprocess.Popen(
        [args.rust, "--panel-port", str(srcp), "--listen-host", "127.0.0.1",
         "--listen-port", str(web), "--source-timeout", str(args.source_timeout),
         "--write-timeout", "3"],
        stdout=log, stderr=subprocess.STDOUT)
    out = {"source_timeout_s": args.source_timeout}
    try:
        assert wait_connected(web, 15), "panel never connected to the fake source"
        time.sleep(1.0)
        reader = PartReader(web, args.seconds)
        th = threading.Thread(target=reader.run)
        th.start()
        start = time.monotonic()
        time.sleep(3.0)
        m0 = metrics(web)
        t_gap0 = time.monotonic()

        # 1. gap: 3 s with the link closed and not listening
        src.go_down()
        connected_after_down = wait_for(web, lambda m: m.get("connected") is False, 5)
        time.sleep(args.gap)
        src.paused = False
        gap_back = wait_for(web, lambda m: m.get("connected") is True, 10)
        gap_back_at = time.monotonic()
        time.sleep(2.5)

        # 2. half a record on the wire, then silence
        m1 = metrics(web)
        t_half0 = time.monotonic()
        src.half = True
        half_reconnects = wait_for(web, lambda m: m.get("source_reconnects", 0) > m1.get("source_reconnects", 0), 10)
        half_at = time.monotonic()
        time.sleep(2.5)

        # 3. 10 s outage: longer than the write timeout, so viewers must simply wait
        m2 = metrics(web)
        src.go_down()
        time.sleep(args.outage)
        src.paused = False
        outage_back = wait_for(web, lambda m: m.get("connected") is True and
                               m.get("source_reconnects", 0) > m2.get("source_reconnects", 0), 12)
        outage_at = time.monotonic()
        th.join(timeout=args.seconds)
        m3 = metrics(web)

        ts = reader.times

        def fps(a, b):
            n = sum(1 for t in ts if a <= t < b)
            return round(n / max(b - a, 0.001), 1)

        out.update({
            "connected_after_link_down": connected_after_down,
            "gap_s": args.gap,
            "gap_reconnect_s": gap_back,
            "gap_fps_before": fps(start + 1, start + 3),
            "gap_fps_after": fps(gap_back_at + 0.5, gap_back_at + 2.5) if gap_back else None,
            "half_record_reconnect_s": half_reconnects,
            "half_fps_after": fps(half_at + 0.5, half_at + 2.5) if half_at else None,
            "outage_s": args.outage,
            "outage_reconnect_s": outage_back,
            "outage_fps_after": fps(outage_at + 0.5, outage_at + 2.5) if outage_back else None,
            "viewer_parts": reader.parts,
            "viewer_bad_parts": reader.bad,
            "viewer_broken": reader.broken,
            "viewer_status": reader.status,
            "viewer_disconnects_delta": m3.get("viewer_disconnects", 0) - m0.get("viewer_disconnects", 0),
            "write_timeouts_delta": m3.get("write_timeouts", 0) - m0.get("write_timeouts", 0),
            "source_reconnects_delta": m3.get("source_reconnects", 0) - m0.get("source_reconnects", 0),
            "connected_final": m3.get("connected"),
        })
        ok = (reader.bad == 0 and reader.broken is None
              and out["connected_after_link_down"] is not None
              and out["gap_reconnect_s"] is not None
              and out["gap_fps_after"] and out["gap_fps_after"] >= 24
              and out["half_record_reconnect_s"] is not None
              and out["half_record_reconnect_s"] <= args.source_timeout + 4
              and out["outage_reconnect_s"] is not None
              and out["outage_fps_after"] and out["outage_fps_after"] >= 24
              and out["viewer_disconnects_delta"] == 0
              and out["source_reconnects_delta"] >= 3
              and out["connected_final"] is True)
        out["ok"] = bool(ok)
        print(("ok " if ok else "FAIL ") + json.dumps(out, ensure_ascii=False), flush=True)
        if args.json:
            with open(args.json, "w") as f:
                json.dump(out, f, indent=1)
        return 0 if ok else 1
    finally:
        panel.terminate()
        try:
            panel.wait(timeout=10)
        except subprocess.TimeoutExpired:
            panel.kill()
        src.stop = True
        src.close_link()


if __name__ == "__main__":
    sys.exit(main())
