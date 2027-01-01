#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Short soak used by the arm64 container job: 1, 4 and 8 viewers for 10 s each,
then two stalled tabs next to one real viewer, then ten reconnects. Runs bench.py
in a child process and asserts the result, so a regression fails CI instead of
printing a number nobody reads.

  python3 ci_soak.py [--rust /usr/local/bin/web-panel] [--seconds 10]
"""

import argparse
import json
import os
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--rust", default=os.path.join(HERE, "target/release/web-panel"))
    p.add_argument("--seconds", type=float, default=10)
    p.add_argument("--min-fps", type=float, default=20.0)
    p.add_argument("--max-rss-mb", type=float, default=150.0)
    args = p.parse_args()

    out = os.path.join(tempfile.gettempdir(), "ci-soak.json")
    r = subprocess.run(
        [sys.executable, os.path.join(HERE, "bench.py"), "sweep", "--impl", "rust",
         "--rust", args.rust, "--viewers", "1,4,8", "--slow", "2", "--reconnects", "10",
         "--seconds", str(args.seconds), "--json", out])
    if r.returncode != 0:
        print("ci_soak: bench.py failed")
        return 1
    rows = json.load(open(out))["rows"]

    problems = []
    for row in rows:
        print("ci_soak:", json.dumps(row, ensure_ascii=False), flush=True)
        v = row.get("viewers")
        if isinstance(v, int):
            if row["fps"] < args.min_fps:
                problems.append(f"{v} viewers: {row['fps']} fps < {args.min_fps}")
            if row["refused"] != 0:
                problems.append(f"{v} viewers: {row['refused']} refused")
            if row["rss_mb"] is None or row["rss_mb"] > args.max_rss_mb:
                problems.append(f"{v} viewers: RSS {row['rss_mb']} MB > {args.max_rss_mb}")
            if row.get("encoded_during", 0) > (args.seconds + 2) * 31:
                problems.append(f"{v} viewers: encoded {row['encoded_during']} frames, more than one per frame")
        elif "stalled" in str(v):
            if row["fps"] < args.min_fps:
                problems.append(f"slow phase: real viewer {row['fps']} fps < {args.min_fps}")
            if row.get("write_timeouts", 0) != 0:
                problems.append(f"slow phase: a stalled tab cost {row['write_timeouts']} write timeouts")
            if row.get("viewers_left", 1) != 0:
                problems.append(f"slow phase: {row.get('viewers_left')} viewer slots left after the tabs closed")
        elif "reconnects" in str(v):
            if row.get("viewers_left", 99) > 2:
                problems.append(f"reconnects: {row.get('viewers_left')} viewer slots leaked")
    # The 8-viewer row is the one the memory work targets.
    eight = [r for r in rows if r.get("viewers") == 8]
    if eight and eight[0].get("rss_mb", 0) > args.max_rss_mb:
        problems.append(f"8 viewers RSS {eight[0]['rss_mb']} MB > {args.max_rss_mb}")
    if problems:
        for p_ in problems:
            print("ci_soak: FAIL", p_)
        return 1
    print("ci_soak: ok")
    return 0


if __name__ == "__main__":
    sys.exit(main())
