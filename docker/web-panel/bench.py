#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Load test for the web panel's frame pipeline, without a phone or a kernel.

Two roles, run as separate processes against the panel server under test:

  bench.py source [--port N] [--fps N] [--width N] [--height N] [--seconds N]
      Stands in for ikernel's panel link: accepts the panel server's connection
      and sends FRAME records (a 16-byte header, then width*height RGBA) at the
      requested rate. --seconds 0 keeps sending until killed.

  bench.py stream [--url URL] [--seconds N]
      Reads a /stream.mjpg multipart stream and reports what the viewer sees:
      frames per second, payload bytes per second, and the inter-frame interval
      distribution (P50/P95/max), which is what a stalled or coalescing encoder
      shows up in.

  bench.py hammer [--url URL] [--seconds N] [--connections N] [--read 0|1]
      Opens N streams at once and, with --read 0, never reads them: the way a
      suspended tab behaves. Reports how many got HTTP 200, how many were
      refused (503), and whether the server survived.

The panel protocol is read from docker/web-panel/src/main.rs: magic 0x42464449
("IDFB" little-endian) with width and height, then the raw RGBA frame.
"""

import argparse
import socket
import statistics
import struct
import sys
import threading
import time

FRAME = 0x42464449


def source(args):
    """Act as the panel link: stream synthetic frames at a fixed rate."""
    srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind((args.host, args.port))
    srv.listen(1)
    print(f"source: listening on {args.host}:{args.port}", flush=True)
    conn, _ = srv.accept()
    conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    print("source: panel server connected", flush=True)

    w, h = args.width, args.height
    # A moving pattern: a constant colour would let a JPEG encoder be fast for
    # reasons that do not exist with a real screen.
    frame = bytearray(w * h * 4)
    for y in range(h):
        row = y * w * 4
        for x in range(w):
            i = row + x * 4
            frame[i] = (x * 255) // w
            frame[i + 1] = (y * 255) // h
            frame[i + 2] = ((x + y) * 255) // (w + h)
            frame[i + 3] = 255
    header = struct.pack("<IIII", FRAME, w, h, 0)

    interval = 1.0 / args.fps if args.fps > 0 else 0
    sent = 0
    started = time.monotonic()
    deadline = started + args.seconds if args.seconds else None
    try:
        while deadline is None or time.monotonic() < deadline:
            due = started + sent * interval
            now = time.monotonic()
            if interval and now < due:
                time.sleep(due - now)
            conn.sendall(header)
            conn.sendall(frame)
            sent += 1
        elapsed = time.monotonic() - started
        print(f"source: sent {sent} frames of {w}x{h} in {elapsed:.2f}s "
              f"({sent / elapsed:.1f} fps offered)", flush=True)
    except (BrokenPipeError, ConnectionResetError):
        elapsed = time.monotonic() - started
        print(f"source: panel server closed after {sent} frames "
              f"({elapsed:.2f}s)", flush=True)
    finally:
        conn.close()
        srv.close()


def _http_get(sock, path, host_header):
    sock.sendall(
        f"GET {path} HTTP/1.1\r\nHost: {host_header}\r\nConnection: close\r\n\r\n"
        .encode()
    )


def stream(args):
    """Measure what a viewer of /stream.mjpg actually receives."""
    host, port = _split_url(args.url)
    sock = socket.create_connection((host, port), timeout=10)
    sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    _http_get(sock, "/stream.mjpg", f"{host}:{port}")

    buf = b""
    deadline = time.monotonic() + args.seconds
    sock.settimeout(args.seconds + 5)
    status = None
    parts, sizes, stamps = 0, [], []
    payload = 0
    while time.monotonic() < deadline:
        try:
            chunk = sock.recv(1 << 16)
        except socket.timeout:
            break
        if not chunk:
            break
        buf += chunk
        if status is None and b"\r\n" in buf:
            status = buf.split(b"\r\n", 1)[0].decode(errors="replace")
            if " 200 " not in status + " ":
                print(f"stream: refused: {status}")
                sock.close()
                return 1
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
            buf = buf[start + length + 2:]
            parts += 1
            sizes.append(length)
            stamps.append(time.monotonic())
            payload += length
    sock.close()

    elapsed = (stamps[-1] - stamps[0]) if len(stamps) > 1 else 0
    fps = (len(stamps) - 1) / elapsed if elapsed > 0 else 0
    gaps = [b - a for a, b in zip(stamps, stamps[1:])]
    if gaps:
        gaps_sorted = sorted(gaps)
        p50 = statistics.median(gaps_sorted) * 1000
        p95 = gaps_sorted[int(len(gaps_sorted) * 0.95) - 1] * 1000
        gmax = gaps_sorted[-1] * 1000
    else:
        p50 = p95 = gmax = 0.0
    print(f"stream: {parts} frames, {fps:.1f} fps, "
          f"{payload / max(args.seconds, 0.001) / 1024:.0f} KiB/s jpeg payload, "
          f"avg {statistics.mean(sizes) / 1024 if sizes else 0:.1f} KiB/frame")
    print(f"stream: inter-frame P50 {p50:.1f} ms  P95 {p95:.1f} ms  max {gmax:.1f} ms")
    return 0


def hammer(args):
    """Open many streams at once, optionally never reading them."""
    host, port = _split_url(args.url)
    results = {"200": 0, "refused": 0, "error": 0}
    lock = threading.Lock()
    sockets = []

    def one():
        try:
            s = socket.create_connection((host, port), timeout=10)
            _http_get(s, "/stream.mjpg", f"{host}:{port}")
            if args.read:
                end = time.monotonic() + args.seconds
                while time.monotonic() < end:
                    if not s.recv(1 << 16):
                        break
            first = s.recv(256)
            with lock:
                sockets.append(s)
                if b" 200 " in first:
                    results["200"] += 1
                elif b" 503 " in first:
                    results["refused"] += 1
                else:
                    results["error"] += 1
        except OSError:
            with lock:
                results["error"] += 1

    threads = [threading.Thread(target=one) for _ in range(args.connections)]
    for t in threads:
        t.start()
    time.sleep(args.seconds)
    print(f"hammer: {args.connections} connections, read={args.read}: "
          f"200={results['200']} 503={results['refused']} error={results['error']}")
    for s in sockets:
        s.close()
    for t in threads:
        t.join(timeout=5)
    return 0


def _split_url(url):
    rest = url.split("://", 1)[-1]
    host, _, port = rest.partition(":")
    return host or "127.0.0.1", int(port.split("/")[0] or 8080)


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    sub = parser.add_subparsers(dest="role", required=True)

    p = sub.add_parser("source", help="stand in for the kernel's panel link")
    p.add_argument("--host", default="127.0.0.1")
    p.add_argument("--port", type=int, default=27042)
    p.add_argument("--fps", type=float, default=30)
    p.add_argument("--width", type=int, default=1170)
    p.add_argument("--height", type=int, default=2532)
    p.add_argument("--seconds", type=float, default=0)
    p.set_defaults(func=source)

    s = sub.add_parser("stream", help="measure a /stream.mjpg viewer")
    s.add_argument("--url", default="http://127.0.0.1:8080")
    s.add_argument("--seconds", type=float, default=10)
    s.set_defaults(func=stream)

    h = sub.add_parser("hammer", help="open many viewers, stalled or reading")
    h.add_argument("--url", default="http://127.0.0.1:8080")
    h.add_argument("--connections", type=int, default=12)
    h.add_argument("--read", type=int, default=0) 
    h.add_argument("--seconds", type=float, default=6)
    h.set_defaults(func=hammer)

    args = parser.parse_args()
    return args.func(args)


if __name__ == "__main__":
    sys.exit(main())
