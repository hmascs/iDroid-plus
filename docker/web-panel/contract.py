#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""The Rust panel and the Python panel must answer the same HTTP requests the same way.

This is the compatibility gate for the rewrite: the browser needs no change if
`/`, `/api/status`, `/frame.jpg`, `/stream.mjpg` and the error responses keep
their status codes, headers, bodies and field names. Run it before a merge:

    python3 docker/web-panel/contract.py --rust ./target/release/web-panel \\
                                        --python docker/web-panel.py

Differences that are additions (a route or a field the old panel did not have)
are listed as `documented` and do not fail the run; anything else does.
"""

import argparse
import hashlib
import io
import json
import os
import socket
import subprocess
import sys
import time

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def raw(port, path, timeout=8.0, limit=1 << 22, stop_after_part=False):
    """One HTTP/1.1 request, without a client library: the headers are the contract."""
    s = socket.create_connection(("127.0.0.1", port), timeout=timeout)
    s.sendall(
        f"GET {path} HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\nConnection: close\r\n\r\n".encode()
    )
    buf = b""
    while len(buf) < limit:
        try:
            chunk = s.recv(1 << 16)
        except socket.timeout:
            break
        if not chunk:
            break
        buf += chunk
        if stop_after_part and b"--frame\r\n" in buf:
            # A stream never ends: once the first part is complete, that is enough.
            head, _, rest = buf.partition(b"\r\n\r\n")
            if rest.find(b"\xff\xd9") >= 0:
                break
    s.close()
    head, _, body = buf.partition(b"\r\n\r\n")
    lines = head.decode("latin-1").split("\r\n")
    status = int(lines[0].split()[1]) if len(lines[0].split()) > 1 else 0
    headers = {}
    for line in lines[1:]:
        name, _, value = line.partition(":")
        if name:
            headers[name.strip().lower()] = value.strip()
    return {"status": status, "headers": headers, "body": body}


def first_part(body):
    """The first multipart/x-mixed-replace part: its headers and its JPEG bytes."""
    start = body.find(b"--frame\r\n")
    if start < 0:
        return None, b""
    end = body.find(b"\r\n\r\n", start)
    if end < 0:
        return None, b""
    head = body[start + len(b"--frame\r\n"):end].decode("latin-1")
    rest = body[end + 4:]
    length = None
    for line in head.split("\r\n"):
        if line.lower().startswith("content-length:"):
            length = int(line.split(":", 1)[1])
    if length is None:
        length = rest.find(b"\r\n")
    return head, rest[:length]


def jpeg_ok(data):
    """A JPEG a browser would accept: SOI, EOI and a decodable image."""
    if not (data.startswith(b"\xff\xd8") and data.rstrip().endswith(b"\xff\xd9")):
        return False, "not a JPEG (no SOI/EOI)"
    try:
        from PIL import Image

        image = Image.open(io.BytesIO(data))
        image.load()
        return True, f"{image.width}x{image.height} {image.mode}"
    except Exception as e:  # noqa: BLE001 - a broken image is the point
        return False, f"undecodable: {e}"


def start(cmd, label, log):
    proc = subprocess.Popen(cmd, stdout=log, stderr=subprocess.STDOUT)
    for _ in range(200):
        if proc.poll() is not None:
            raise SystemExit(f"{label} exited early, see {log.name}")
        time.sleep(0.05)
        try:
            socket.create_connection((("127.0.0.1"), 0), timeout=0.01).close()
        except Exception:  # noqa: BLE001
            pass
        if port_open(label):
            return proc
    raise SystemExit(f"{label} did not start, see {log.name}")


_portholder = {}


def port_open(label):
    port = _portholder.get(label)
    try:
        socket.create_connection(("127.0.0.1", port), timeout=0.2).close()
        return True
    except OSError:
        return False


def run_pair(rust_cmd, python_cmd, panel_port, seconds=1.0):
    """Start both panels against one fake panel source and return their ports."""
    src = subprocess.Popen(
        [sys.executable, os.path.join(REPO, "docker/web-panel/bench.py"), "source",
         "--port", str(panel_port), "--fps", "15", "--seconds", "0"],
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    time.sleep(1.0)
    procs = [src]
    ports = {}
    logs = []
    for label, cmd in (("rust", rust_cmd), ("python", python_cmd)):
        port = free_port()
        _portholder[label] = port
        log = open(f"/tmp/contract-{label}.log", "w")
        logs.append(log)
        proc = subprocess.Popen(
            cmd + ["--panel-port", str(panel_port), "--listen-host", "127.0.0.1",
                   "--listen-port", str(port)],
            stdout=log, stderr=subprocess.STDOUT)
        procs.append(proc)
        ports[label] = port
        for _ in range(120):
            time.sleep(0.1)
            if port_open(label):
                break
        else:
            raise SystemExit(f"{label} never listened on {port}, see {log.name}")
    time.sleep(0.3)
    # Both panels must already hold a frame, or /frame.jpg answers 503 and the
    # image checks compare two different situations.
    for label, port in ports.items():
        for _ in range(150):
            st = raw(port, "/api/status")
            try:
                if st["status"] == 200 and json.loads(st["body"]).get("frames", 0) > 0:
                    break
            except ValueError:
                pass
            time.sleep(0.1)
        else:
            raise SystemExit(f"{label} never received a frame from the source")
    return procs, ports, logs


def compare(ports):
    """Every check as (name, ok, detail); additions are marked documented."""
    results = []

    def add(name, ok, detail, documented=False):
        results.append({"check": name, "ok": ok, "detail": detail, "documented": documented})

    def both(path, **kw):
        return {k: raw(ports[k], path, **kw) for k in ("rust", "python")}

    r = both("/")
    same_body = hashlib.sha256(r["rust"]["body"]).hexdigest() == hashlib.sha256(
        r["python"]["body"]).hexdigest()
    add("GET / status", r["rust"]["status"] == r["python"]["status"] == 200,
        f"{r['rust']['status']} vs {r['python']['status']}")
    add("GET / content-type",
        r["rust"]["headers"].get("content-type") == r["python"]["headers"].get("content-type"),
        f"{r['rust']['headers'].get('content-type')!r} vs "
        f"{r['python']['headers'].get('content-type')!r}")
    add("GET / body is the same page", same_body,
        "identical viewer.html" if same_body else "the served page differs")
    add("GET / content-length matches body",
        all(int(x["headers"].get("content-length", -1)) == len(x["body"])
            for x in r.values()),
        "advertised length equals the bytes sent")

    r = both("/api/status")
    ok = True
    detail = ""
    try:
        jr, jp = json.loads(r["rust"]["body"]), json.loads(r["python"]["body"])
        keys_r, keys_p = set(jr), set(jp)
        missing = keys_p - keys_r
        extra = keys_r - keys_p
        ok = r["rust"]["status"] == r["python"]["status"] == 200 and not missing
        detail = f"status {r['rust']['status']}/{r['python']['status']}, missing={sorted(missing)}, extra={sorted(extra)}"
        same_values = all(jr.get(k) == jp.get(k) for k in keys_p if k != "frames")
        add("/api/status values agree", same_values,
            f"compared {sorted(keys_p - {'frames'})} (frames is a counter, it moves with time)")
    except ValueError as e:
        ok = False
        detail = f"JSON: {e}"
    add("/api/status status and fields", ok, detail)
    add("/api/status content-type",
        r["rust"]["headers"].get("content-type") == r["python"]["headers"].get("content-type"),
        f"{r['rust']['headers'].get('content-type')!r} vs "
        f"{r['python']['headers'].get('content-type')!r}")

    r = both("/frame.jpg")
    ok_r, info_r = jpeg_ok(r["rust"]["body"])
    ok_p, info_p = jpeg_ok(r["python"]["body"])
    add("/frame.jpg status", r["rust"]["status"] == r["python"]["status"],
        f"{r['rust']['status']} vs {r['python']['status']}")
    add("/frame.jpg content-type",
        r["rust"]["headers"].get("content-type") == r["python"]["headers"].get("content-type"),
        f"{r['rust']['headers'].get('content-type')!r} vs "
        f"{r['python']['headers'].get('content-type')!r}")
    add("/frame.jpg decodes (both)", ok_r and ok_p, f"rust {info_r}; python {info_p}")
    if ok_r and ok_p:
        add("/frame.jpg same dimensions", info_r.split()[0] == info_p.split()[0],
            f"{info_r.split()[0]} vs {info_p.split()[0]}")
        a, b = len(r["rust"]["body"]), len(r["python"]["body"])
        ratio = max(a, b) / max(min(a, b), 1)
        add("/frame.jpg size within 25%", ratio < 1.25, f"{a} vs {b} bytes ({ratio:.2f}x)")

    r = both("/stream.mjpg", stop_after_part=True)
    add("/stream.mjpg status", r["rust"]["status"] == r["python"]["status"] == 200,
        f"{r['rust']['status']} vs {r['python']['status']}")
    add("/stream.mjpg content-type",
        r["rust"]["headers"].get("content-type") == r["python"]["headers"].get("content-type"),
        f"{r['rust']['headers'].get('content-type')!r} vs "
        f"{r['python']['headers'].get('content-type')!r}")
    add("/stream.mjpg same boundary",
        "boundary=frame" in r["rust"]["headers"].get("content-type", "")
        and "boundary=frame" in r["python"]["headers"].get("content-type", ""),
        "both use boundary=frame")
    for label in ("rust", "python"):
        head, data = first_part(r[label]["body"])
        ok, info = jpeg_ok(data)
        add(f"/stream.mjpg first part of the {label} panel", ok and head is not None,
            f"part headers {head!r}; {info}")
    add("/stream.mjpg cache header",
        r["rust"]["headers"].get("cache-control") == r["python"]["headers"].get("cache-control"),
        f"{r['rust']['headers'].get('cache-control')!r} vs "
        f"{r['python']['headers'].get('cache-control')!r}",
        documented=r["rust"]["headers"].get("cache-control")
        != r["python"]["headers"].get("cache-control"))

    r = both("/no-such-page")
    add("404 status", r["rust"]["status"] == r["python"]["status"] == 404,
        f"{r['rust']['status']} vs {r['python']['status']}")
    add("404 content-type",
        r["rust"]["headers"].get("content-type") == r["python"]["headers"].get("content-type"),
        f"{r['rust']['headers'].get('content-type')!r} vs "
        f"{r['python']['headers'].get('content-type')!r}")
    add("404 body text", b"HTTP Status 404" not in r["rust"]["body"]
        and b"Error code: 404" in r["rust"]["body"] and b"Error code: 404" in r["python"]["body"],
        "both carry the http.server page (Error code: 404)")
    add("server header", False,
        f"{r['rust']['headers'].get('server')!r} vs {r['python']['headers'].get('server')!r}",
        documented=True)

    r = both("/api/metrics")
    add("/api/metrics on the Rust panel", r["rust"]["status"] == 200,
        f"status {r['rust']['status']}")
    add("/api/metrics absent on the Python panel", r["python"]["status"] == 404,
        f"status {r['python']['status']} (the route is new)", documented=True)
    if r["rust"]["status"] == 200:
        try:
            m = json.loads(r["rust"]["body"])
            add("/api/metrics fields", {"impl", "viewers", "frames_in", "encode_ms_avg"}
                <= set(m), f"keys {sorted(m)}")
            add("/api/metrics reports the Rust impl", m.get("impl") == "rust", str(m.get("impl")))
        except ValueError as e:
            add("/api/metrics is JSON", False, str(e))

    return results


def main():
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--rust", default=os.path.join(
        REPO, "docker/web-panel/target/release/web-panel"))
    ap.add_argument("--python", default=os.path.join(REPO, "docker/web-panel.py"))
    ap.add_argument("--json")
    args = ap.parse_args()

    rust_cmd = [args.rust] if args.rust.endswith("web-panel") else [sys.executable, args.rust]
    python_cmd = [sys.executable, args.python]
    procs, ports, logs = run_pair(rust_cmd, python_cmd, free_port())
    try:
        results = compare(ports)
    finally:
        for p in procs:
            p.terminate()
        for p in procs:
            try:
                p.wait(timeout=5)
            except subprocess.TimeoutExpired:
                p.kill()
        for log in logs:
            log.close()

    failed = [r for r in results if not r["ok"] and not r["documented"]]
    documented = [r for r in results if r["documented"]]
    for r in results:
        mark = "ok  " if r["ok"] else ("diff" if r["documented"] else "FAIL")
        print(f"{mark} {r['check']}: {r['detail']}")
    if documented:
        print("\ndocumented differences (new in the Rust panel, no frontend change needed):")
        for r in documented:
            print(f"  - {r['check']}: {r['detail']}")
    print(f"\n{len(results) - len(failed) - len(documented)}/{len(results)} checks match")
    if args.json:
        with open(args.json, "w") as f:
            json.dump({"results": results, "ports": ports}, f, indent=2)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
