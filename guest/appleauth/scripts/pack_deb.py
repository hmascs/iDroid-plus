#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Join control.tar.gz and data.tar.gz into a .deb: pack_deb.py CONTROL DATA OUTPUT."""

import sys
import time
from pathlib import Path


def ar_member(name: str, data: bytes, mtime: int) -> bytes:
    if len(name) > 16:
        raise ValueError(f"ar member name too long: {name}")
    header = f"{name:<16}{mtime:<12d}{0:<6d}{0:<6d}{'100644':<8}{len(data):<10d}`\n"
    return header.encode("ascii") + data + (b"\n" if len(data) % 2 else b"")


def main() -> int:
    control, data, output = map(Path, sys.argv[1:])
    now = int(time.time())
    output.write_bytes(
        b"!<arch>\n"
        + ar_member("debian-binary", b"2.0\n", now)
        + ar_member("control.tar.gz", control.read_bytes(), now)
        + ar_member("data.tar.gz", data.read_bytes(), now)
    )
    print("Built:", output, output.stat().st_size, "bytes")
    return 0


if __name__ == "__main__":
    sys.exit(main())
