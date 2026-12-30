#!/usr/bin/env python3
"""Validate the actual JNI libraries packaged by Gradle, including ELF page alignment."""
import hashlib
import json
from pathlib import Path
import struct
import sys
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]


def require(condition, message):
    if not condition:
        raise ValueError(message)


def check_elf(name, data, abi):
    require(data[:6] == b"\x7fELF\x02\x01", f"{name}: expected a 64-bit little endian ELF")
    machine = struct.unpack_from("<H", data, 18)[0]
    require(machine == {"arm64-v8a": 183, "x86_64": 62}[abi], f"{name}: wrong architecture")
    base = struct.unpack_from("<Q", data, 32)[0]
    size, count = struct.unpack_from("<HH", data, 54)
    loads = 0
    for n in range(count):
        start = base + n * size
        if struct.unpack_from("<I", data, start)[0] == 1:
            loads += 1
            alignment = struct.unpack_from("<Q", data, start + 48)[0]
            offset, address = struct.unpack_from("<QQ", data, start + 8)
            require(alignment >= 16384 and (address - offset) % 16384 == 0,
                    f"{name}: load segment incompatible with 16 KiB pages")
    require(loads > 0, f"{name}: no load segments")


def check(apk, manifest):
    abi = manifest["abi"]
    with ZipFile(apk) as archive:
        require(archive.testzip() is None, f"{apk}: invalid zip")
        hashes = manifest["sha256"].copy()
        require(set(hashes) == {"libettun.so", "libet_android.so", "libhev-socks5-tunnel.so"},
                "Incomplete set of native components")
        for name in archive.namelist():
            require(not name.endswith((".toml", ".jks", ".key", ".p12", ".keystore")), "Unexpected private file")
            if not name.endswith((".so", ".dex")):
                continue
            data = archive.read(name)
            for private_path in (b"/Users/", b"/home/runner/work/", str(Path.home()).encode() + b"/"):
                require(private_path not in data, f"{name}: detected private build path")
            if not name.endswith(".so"):
                continue
            require(name.startswith(f"lib/{abi}/"), f"{name}: unexpected ABI")
            check_elf(name, data, abi)
            expected = hashes.pop(Path(name).name, None)
            if expected:
                require(hashlib.sha256(data).hexdigest() == expected, f"{name}: packaged binary hash mismatch")
        require(not hashes, "Missing packaged JNI binaries")
    print(f"{Path(apk).name}: {abi}, native digests and 16 KiB ELF alignment verified")


if __name__ == "__main__":
    require(len(sys.argv) > 1, "Supply one or more APK paths")
    manifest = json.loads((ROOT / "app/build/generated/upstream.json").read_text())
    for apk in sys.argv[1:]:
        check(apk, manifest)
