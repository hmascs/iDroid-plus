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
import json
import os
import socket
import statistics
import struct
import subprocess
import sys
import threading
import time

FRAME = 0x42464449


def _free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def source(args):
    """Act as the panel link: stream synthetic frames at a fixed rate.

    More than one client is served at once (thread per connection): the contract
    test runs the Rust and the Python panel against one source, and the panel link
    itself reconnects after a drop.
    """
    srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind((args.host, args.port))
    srv.listen(8)
    print(f"source: listening on {args.host}:{args.port}", flush=True)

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

    def serve(conn, which):
        conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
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
            print(f"source: #{which} sent {sent} frames of {w}x{h} in {elapsed:.2f}s "
                  f"({sent / max(elapsed, 1e-9):.1f} fps offered)", flush=True)
        except (BrokenPipeError, ConnectionResetError):
            print(f"source: #{which} panel server closed after {sent} frames", flush=True)
        finally:
            conn.close()

    which = 0
    try:
        while True:
            conn, _ = srv.accept()
            which += 1
            print(f"source: panel server #{which} connected", flush=True)
            threading.Thread(target=serve, args=(conn, which), daemon=True).start()
    except KeyboardInterrupt:
        pass
    finally:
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


def _viewer(url, seconds, results, index, slow=False):
    """One viewer for the sweep: count frames, keep the stamps, note the first."""
    host, port = _split_url(url)
    rec = {"index": index, "frames": 0, "bytes": 0, "stamps": [], "first_ms": None,
           "status": None, "slow": slow}
    try:
        sock = socket.create_connection((host, port), timeout=10)
        sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        _http_get(sock, "/stream.mjpg", f"{host}:{port}")
        if slow:
            # The shape of a suspended tab: the connection is made, the request is
            # sent, and nothing is ever read. The server must not pay for it.
            first = sock.recv(64)
            rec["status"] = first.split(b"\r\n", 1)[0].decode(errors="replace") or "no answer"
            time.sleep(seconds)
            sock.close()
            results[index] = rec
            return
        buf = b""
        sock.settimeout(seconds + 5)
        deadline = time.monotonic() + seconds
        started = time.monotonic()
        while time.monotonic() < deadline:
            chunk = sock.recv(1 << 16)
            if not chunk:
                break
            buf += chunk
            if rec["status"] is None and b"\r\n" in buf:
                rec["status"] = buf.split(b"\r\n", 1)[0].decode(errors="replace")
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
                rec["frames"] += 1
                rec["bytes"] += length
                now = time.monotonic()
                rec["stamps"].append(now)
                if rec["first_ms"] is None:
                    rec["first_ms"] = (now - started) * 1000
        sock.close()
    except OSError as e:
        rec["status"] = f"error: {e}"
    results[index] = rec


def _proc_sample(pid):
    """RSS in KiB and CPU seconds from /proc, or (None, None) if the pid is gone."""
    try:
        with open(f"/proc/{pid}/stat") as f:
            fields = f.read().split()
        ticks = int(fields[13]) + int(fields[14])
        hz = os.sysconf("SC_CLK_TCK")
        cpu = ticks / hz
    except (OSError, IndexError, ValueError):
        cpu = None
    try:
        with open(f"/proc/{pid}/status") as f:
            rss = next((int(line.split()[1]) for line in f if line.startswith("VmRSS")), None)
    except (OSError, StopIteration):
        rss = None
    return rss, cpu


def _metrics(url):
    host, port = _split_url(url)
    try:
        sock = socket.create_connection((host, port), timeout=5)
        _http_get(sock, "/api/metrics", f"{host}:{port}")
        data = b""
        while True:
            chunk = sock.recv(1 << 16)
            if not chunk:
                break
            data += chunk
        sock.close()
        body = data.partition(b"\r\n\r\n")[2]
        return json.loads(body)
    except (OSError, ValueError):
        return None


def _drain(url, seconds):
    """Wait until no viewer and no connection is left: the previous step's sockets
    are closed by the client, but the server notices on the next frame, and a
    measurement that starts in that window refuses viewers for the wrong reason."""
    deadline = time.monotonic() + seconds + 10
    while time.monotonic() < deadline:
        m = _metrics(url)
        if m is None:
            return
        if m.get("viewers", 0) == 0 and m.get("conns", 0) == 0:
            return
        time.sleep(0.2)


def _pct(values, q):
    if not values:
        return 0.0
    ordered = sorted(values)
    return ordered[min(len(ordered) - 1, int(len(ordered) * q))] * 1000


def sweep(args):
    """The matrix: 1/4/8/12 viewers, stalled viewers, reconnect churn, one impl at a time."""
    impl_cmd = {
        "rust": [args.rust],
        "python": [sys.executable, args.python],
    }.get(args.impl)
    if impl_cmd is None:
        print(f"sweep: --impl must be rust or python, not {args.impl}")
        return 2
    panel_port = _free_port()
    web_port = _free_port()
    here = os.path.dirname(os.path.abspath(__file__))
    src = subprocess.Popen(
        [sys.executable, os.path.join(here, "bench.py"), "source", "--port", str(panel_port),
         "--fps", str(args.fps), "--seconds", "0",
         "--width", str(args.width), "--height", str(args.height)],
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    log = open(f"/tmp/sweep-{args.impl}.log", "w")
    server = subprocess.Popen(
        impl_cmd + ["--panel-port", str(panel_port), "--listen-host", "127.0.0.1",
                    "--listen-port", str(web_port)],
        stdout=log, stderr=subprocess.STDOUT,
        env={**os.environ, **({"IDROID_WEB_PANEL_MAX_VIEWERS": str(args.max_viewers)}
                              if args.impl == "rust" else {})})
    url = f"http://127.0.0.1:{web_port}"
    for _ in range(100):
        time.sleep(0.1)
        try:
            socket.create_connection(("127.0.0.1", web_port), timeout=0.2).close()
            break
        except OSError:
            if server.poll() is not None:
                print(f"sweep: {args.impl} panel exited, see /tmp/sweep-{args.impl}.log")
                return 2
    time.sleep(1.0)  # first frame through the panel link

    rows = []
    try:
        for viewers in args.viewers:
            _drain(url, args.seconds)
            before = _metrics(url)
            rss0, cpu0 = _proc_sample(server.pid)
            results = {}
            threads = [threading.Thread(target=_viewer,
                                        args=(url, args.seconds, results, i))
                       for i in range(viewers)]
            for t in threads:
                t.start()
            for t in threads:
                t.join(timeout=args.seconds + 15)
            rss1, cpu1 = _proc_sample(server.pid)
            after = _metrics(url)
            gaps = []
            served = []
            for i in range(viewers):
                rec = results.get(i) or {}
                stamps = rec.get("stamps") or []
                gaps += [b - a for a, b in zip(stamps, stamps[1:])]
                if rec.get("frames"):
                    served.append(rec["frames"] / args.seconds)
            fps = statistics.mean(served) if served else 0.0
            refused = sum(1 for r in results.values() if r and "503" in str(r.get("status")))
            row = {
                "impl": args.impl, "viewers": viewers, "fps": round(fps, 1),
                "p50_ms": round(_pct(gaps, 0.50), 1), "p95_ms": round(_pct(gaps, 0.95), 1),
                "p99_ms": round(_pct(gaps, 0.99), 1),
                "first_frame_ms": round(statistics.median(
                    [r["first_ms"] for r in results.values() if r and r.get("first_ms")]),
                    1) if any(r and r.get("first_ms") for r in results.values()) else None,
                "refused": refused,
                "rss_mb": round((rss1 or 0) / 1024, 1),
                "rss_delta_mb": round(((rss1 or 0) - (rss0 or 0)) / 1024, 1),
                "cpu_s": round((cpu1 or 0) - (cpu0 or 0), 2),
                "cpu_per_viewer": round((((cpu1 or 0) - (cpu0 or 0)) / args.seconds
                                         / max(viewers, 1)) * 100, 1),
                "bandwidth_kib_s": round(sum((r or {}).get("bytes", 0)
                                             for r in results.values())
                                         / args.seconds / 1024),
            }
            if after:
                row["server_frames_encoded"] = after.get("frames_encoded")
                row["server_frames_dropped"] = after.get("frames_dropped")
                row["server_encode_ms_avg"] = round(after.get("encode_ms_avg", 0), 2)
                row["server_queued"] = after.get("queued")
                row["server_write_timeouts"] = after.get("write_timeouts")
                if before:
                    row["encoded_during"] = (after.get("frames_encoded", 0)
                                             - before.get("frames_encoded", 0))
            rows.append(row)
            print(f"sweep: {args.impl} {viewers} viewer(s): {fps:.1f} fps, "
                  f"P50 {row['p50_ms']} ms, P95 {row['p95_ms']} ms, "
                  f"RSS {row['rss_mb']} MB, CPU {row['cpu_s']} s, refused {refused}",
                  flush=True)

        # Stalled viewers next to one real one: the limit has to absorb them.
        if args.slow:
            _drain(url, args.seconds)
            before = _metrics(url)
            results = {}
            threads = [threading.Thread(target=_viewer,
                                        args=(url, args.seconds, results, i, True))
                       for i in range(args.slow)]
            threads.append(threading.Thread(target=_viewer,
                                            args=(url, args.seconds, results, args.slow)))
            for t in threads:
                t.start()
            for t in threads:
                t.join(timeout=args.seconds + 15)
            real = results.get(args.slow) or {}
            # The clients just closed; the panel notices a closed tab on its next
            # frame or on its 200 ms peek, so give it that before counting slots.
            time.sleep(0.6)
            after = _metrics(url)
            # The counters are cumulative for the life of the server, so this
            # phase reports the delta it caused, not the total since startup.
            drops = 0
            if before and after:
                drops = (after.get("write_timeouts", 0) + after.get("viewer_disconnects", 0)
                         - before.get("write_timeouts", 0)
                         - before.get("viewer_disconnects", 0))
            row = {
                "impl": args.impl, "viewers": f"{args.slow} stalled + 1 real",
                "fps": round(real.get("frames", 0) / args.seconds, 1),
                "stalled_accepted": sum(1 for i in range(args.slow)
                                        if (results.get(i) or {}).get("status") == "stalled"),
                "refused": sum(1 for r in results.values() if r and "503" in str(r.get("status"))),
                "write_timeouts": (after.get("write_timeouts", 0)
                                   - before.get("write_timeouts", 0)) if before and after else None,
                "viewer_disconnects": (after.get("viewer_disconnects", 0)
                                       - before.get("viewer_disconnects", 0))
                                      if before and after else None,
                # Frames a behind viewer could not take and was given a newer one
                # instead: the stream keeps going, it is not cut.
                "frames_skipped": (after.get("frames_skipped", 0)
                                   - before.get("frames_skipped", 0))
                                  if before and after else None,
                "viewers_left": (after or {}).get("viewers"),
            }
            rows.append(row)
            print(f"sweep: {args.impl} {args.slow} stalled + 1 real: "
                  f"real viewer {row['fps']:.1f} fps, refused {row['refused']}, "
                  f"skipped {row['frames_skipped']}, write timeouts {row['write_timeouts']}, "
                  f"viewers left {row['viewers_left']}", flush=True)

        # Reconnect churn: a tab that keeps reloading must not leak threads or slots.
        if args.reconnects:
            started = time.monotonic()
            ok = 0
            for _ in range(args.reconnects):
                results = {}
                _viewer(url, 0.4, results, 0)
                if (results.get(0) or {}).get("frames"):
                    ok += 1
            after = _metrics(url)
            rows.append({
                "impl": args.impl,
                "viewers": f"{args.reconnects} reconnects",
                "reconnect_ok": ok,
                "elapsed_s": round(time.monotonic() - started, 1),
                "viewers_left": (after or {}).get("viewers"),
                "conns_left": (after or {}).get("conns"),
            })
            print(f"sweep: {args.impl} {args.reconnects} reconnects: {ok} served, "
                  f"viewers left {(after or {}).get('viewers')}, "
                  f"conns left {(after or {}).get('conns')}", flush=True)
    finally:
        server.terminate()
        try:
            server.wait(timeout=10)
        except subprocess.TimeoutExpired:
            server.kill()
        src.terminate()
        log.close()

    if args.json:
        with open(args.json, "w") as f:
            json.dump({"impl": args.impl, "fps_offered": args.fps,
                       "size": [args.width, args.height], "rows": rows}, f, indent=2)
        print(f"sweep: wrote {args.json}")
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

    here = os.path.dirname(os.path.abspath(__file__))
    w = sub.add_parser("sweep", help="measure one implementation over a viewer matrix")
    w.add_argument("--impl", choices=["rust", "python"], default="rust")
    w.add_argument("--rust", default=os.path.join(here, "target/release/web-panel"))
    w.add_argument("--python", default=os.path.join(os.path.dirname(here), "web-panel.py"))
    w.add_argument("--viewers", default="1,4,8,12",
                   help="comma-separated viewer counts, one measurement each")
    w.add_argument("--slow", type=int, default=4,
                   help="stalled viewers next to one real one (0 to skip)")
    w.add_argument("--reconnects", type=int, default=10,
                   help="connect, read a few frames and close, this many times")
    w.add_argument("--seconds", type=float, default=10)
    w.add_argument("--fps", type=float, default=30)
    w.add_argument("--width", type=int, default=1170)
    w.add_argument("--height", type=int, default=2532)
    w.add_argument("--max-viewers", type=int, default=8)
    w.add_argument("--json")
    w.set_defaults(func=sweep)

    args = parser.parse_args()
    if args.role == "sweep":
        args.viewers = [int(v) for v in args.viewers.split(",") if v.strip()]
    return args.func(args)


if __name__ == "__main__":
    sys.exit(main())
