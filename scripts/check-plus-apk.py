#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Check a local Plus phone candidate against a previously trusted APK before handoff."""

import argparse
import hashlib
from pathlib import Path
import re
import struct
import subprocess
from zipfile import ZIP_STORED, ZipFile

ROOT = Path(__file__).resolve().parents[1]
LIBS = ("ikernel", "fwprep", "idroidpanel", "idroidrelay", "idroidkeygrab",
        "gpuhost", "reims_vgpu", "reims_vgpu_compile", "idroid_vulkan",
        "vulkan_panfrost", "vulkan_freedreno")
GUEST = ("daemons/idroid-daemon", "daemons/idroid-camera-zoom.dylib",
         "daemons/idroid-sensors.dylib", "daemons/idroid-status-bar.dylib",
         "daemons/idroid-map-snapshot.dylib", "daemons/idroid-airdrop.dylib",
         "audio/iDroidAudio.driver/iDroidAudio", "camera/ISP.mediacapture",
         "airplay/H264H7.videoencoder", "gpu/reims-graphics.bundle/reims-graphics",
         "hooks-ios/SystemHook-idroid.dylib", "hooks-ios/launchdhook-idroid.dylib")


def require(ok, reason):
    if not ok:
        raise SystemExit(reason)


def identity(tools, apk):
    def run(tool, *args):
        return subprocess.check_output([tools / tool, *args, apk], text=True)
    certs = re.findall(r"certificate SHA-256 digest: ([a-f0-9]{64})",
                       run("apksigner", "verify", "--print-certs"))
    info = run("aapt2", "dump", "badging")
    match = re.search(r"package: name='com[.]antutu[.]ABenchMark' versionCode='(\d+)'", info)
    require(match and certs, f"Unexpected package or certificate in {apk}")
    return set(certs), int(match[1])


def check_elf(data, name):
    require(data[:6] == b"\x7fELF\x02\x01" and struct.unpack_from("<H", data, 18)[0] == 183,
            f"Expected ARM64 ELF in {name}")
    offset, = struct.unpack_from("<Q", data, 32)
    stride, count = struct.unpack_from("<HH", data, 54)
    headers = [struct.unpack_from("<IIQQQQQQ", data, offset + i * stride) for i in range(count)]
    loads = [h for h in headers if h[0] == 1]
    require(loads and all(h[-1] >= 16384 for h in loads), f"Bad 16 KB alignment in {name}")


def has_arm64(data):
    magic = bytes.fromhex("cffaedfe0c000001")
    if data.startswith(magic):
        return True
    if not data.startswith(bytes.fromhex("cafebabe")):
        return False
    count, = struct.unpack_from(">I", data, 4)
    for i in range(count):
        cpu, _, offset, size, _ = struct.unpack_from(">5I", data, 8 + i * 20)
        if cpu == 0x100000C and offset + size <= len(data) and data.startswith(magic, offset):
            return True
    return False


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--previous", type=Path, required=True)
    parser.add_argument("--tools", type=Path, required=True, help="Android SDK build-tools directory")
    args = parser.parse_args()
    certs, version = identity(args.tools, args.apk)
    old, previous = identity(args.tools, args.previous)
    require(certs == old and version > previous, "Signing certificate mismatch or version did not advance")
    subprocess.run([args.tools / "zipalign", "-c", "-P", "16", "4", args.apk], check=True)
    with ZipFile(args.apk) as apk:
        require(len(set(apk.namelist())) == len(apk.namelist()) and not apk.testzip(), "Invalid ZIP")
        required = {f"lib/arm64-v8a/lib{lib}.so" for lib in LIBS}
        required.update("assets/" + guest for guest in GUEST)
        required.add("assets/revision.txt")
        missing = sorted(required.difference(apk.namelist()))
        require(not missing, "Missing APK components: " + ", ".join(missing))
        for lib in LIBS:
            name = f"lib/arm64-v8a/lib{lib}.so"
            check_elf(apk.read(name), name)
        for guest in GUEST:
            data = apk.read("assets/" + guest)
            require(has_arm64(data), f"Expected ARM64 Mach-O in {guest}")
        require("assets/gpu/reims-graphics.bundle/wire-version-3" in apk.namelist(), "Missing GPU protocol")
        # AAPT2 shortens file paths for release APKs. Resolve the resource by its name.
        resources = subprocess.check_output([args.tools / "aapt2", "dump", "resources", args.apk], text=True)
        match = re.search(r"raw/idroid_boot\s+\(\) \(file\) (res/\S+)", resources)
        require(match, "Missing boot movie resource")
        movie = match[1]
        require(apk.getinfo(movie).compress_type == ZIP_STORED and apk.read(movie) == (ROOT / "app/res/raw/idroid_boot.mp4").read_bytes(),
                "Missing, compressed or stale boot movie")
        revision = apk.read("assets/revision.txt").decode().strip()
        require(re.fullmatch("[0-9a-f]{40}", revision), "Missing clean source revision")
        print(f"Plus versionCode={version} revision={revision} SHA256={hashlib.sha256(args.apk.read_bytes()).hexdigest()}")


if __name__ == "__main__":
    main()
