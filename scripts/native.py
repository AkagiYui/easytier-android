#!/usr/bin/env python3
"""Build the pinned EasyTier core, JNI bridge and narrowly scoped TUN helper."""
import hashlib
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess
import tempfile
import tunnel

ROOT = Path(__file__).resolve().parents[1]
CACHE = ROOT / ".work"
CORE = CACHE / "source"
VERSION = "2.7.2"
REV = "2d5d1c9ee8538dbed4e3111f4f19e73a279a7d3c"
SHA = "7e6201bbe478aeeb7729338ebc571dbc19a9e6475a1de3fdd727f49ea485141c"
NDK = "28.2.13676358"
ABI = os.environ.get("ET_ANDROID_ABI", "arm64-v8a")
TARGET = {"arm64-v8a": "aarch64-linux-android", "x86_64": "x86_64-linux-android"}[ABI]
OUT = ROOT / "app/build/generated/native" / ABI
ARCHIVE = CACHE / "easytier-272.tar.gz"


def run(args, **options):
    subprocess.run([str(x) for x in args], check=True, **options)


def digest(p):
    return hashlib.sha256(p.read_bytes()).hexdigest()


def prepare():
    CACHE.mkdir(exist_ok=True)
    if not ARCHIVE.exists():
        with tempfile.NamedTemporaryFile(dir=CACHE, delete=False) as f:
            run(["curl", "-fLsS", "--retry", "4", "--max-time", "180",
                 "https://codeload.github.com/EasyTier/EasyTier/tar.gz/" + REV, "-o", f.name])
            if digest(Path(f.name)) != SHA:
                raise RuntimeError("EasyTier source hash mismatch")
            Path(f.name).replace(ARCHIVE)
    if digest(ARCHIVE) != SHA:
        raise RuntimeError("EasyTier source hash mismatch")
    patches = sorted((ROOT / "native").glob("*.patch"))
    key = SHA + "".join(digest(p) for p in patches) + digest(Path(__file__))
    marker = CORE / ".prepared"
    if not marker.exists() or marker.read_text() != key:
        if CORE.exists():
            shutil.rmtree(CORE)
        CORE.mkdir()
        run(["tar", "-xzf", ARCHIVE, "--strip-components", "1"], cwd=CORE)
        for patch in patches:
            run(["patch", "-p1", "-i", patch], cwd=CORE)
        marker.write_text(key)
    dest = CORE / "et-android"
    if dest.exists():
        shutil.rmtree(dest)
    shutil.copytree(ROOT / "native/src", dest / "src")
    shutil.copyfile(ROOT / "native/Cargo.toml", dest / "Cargo.toml")
    shutil.copyfile(ROOT / "native/build.rs", dest / "build.rs")
    power = ROOT / "native/mobile_power.rs"
    if power.exists():
        destination = CORE / "easytier-core/src/mobile_power.rs"
        if not destination.exists() or digest(destination) != digest(power):
            shutil.copyfile(power, destination)


def build():
    prepare()
    env = os.environ.copy()
    sdk = Path(env.get("ANDROID_HOME") or env.get("ANDROID_SDK_ROOT") or Path.home() / "Library/Android/sdk")
    ndk = Path(env.get("ET_ANDROID_NDK") or sdk / "ndk" / NDK)
    tools = ndk / "toolchains/llvm/prebuilt" / (platform.system().lower() + "-x86_64")
    cc = tools / f"bin/{TARGET}26-clang"
    target_env = TARGET.replace("-", "_")
    if not cc.is_file():
        raise RuntimeError(f"NDK {NDK} missing at {ndk}")
    env.update(
        CARGO_PROFILE_RELEASE_LTO="off", CARGO_PROFILE_RELEASE_CODEGEN_UNITS="16",
        CARGO_PROFILE_RELEASE_OPT_LEVEL="s", CARGO_PROFILE_RELEASE_STRIP="symbols",
        **{
            f"CARGO_TARGET_{target_env.upper()}_LINKER": str(cc),
            f"CC_{target_env}": str(cc),
            # Rust remapping alone doesn't cover __FILE__ in native dependencies.
            f"CFLAGS_{target_env}": f"-ffile-prefix-map={Path.home()}=/builder -ffile-prefix-map={ROOT}=/src",
            f"CXXFLAGS_{target_env}": f"-ffile-prefix-map={Path.home()}=/builder -ffile-prefix-map={ROOT}=/src",
            f"AR_{target_env}": str(tools / "bin/llvm-ar"),
            f"CXX_{target_env}": str(tools / f"bin/{TARGET}26-clang++"),
            f"BINDGEN_EXTRA_CLANG_ARGS_{target_env}": f'--target={TARGET}26 --sysroot={tools / "sysroot"}',
        },
        RUSTUP_TOOLCHAIN=env.get("ET_RUST_TOOLCHAIN", "stable"),
        RUSTFLAGS=f"-Clink-arg=-Wl,-z,max-page-size=16384 --remap-path-prefix={ROOT}=/src --remap-path-prefix={Path.home()}=/builder")
    target = CACHE / "target"
    OUT.mkdir(parents=True, exist_ok=True)
    tunnel_sources = tunnel.build(ndk, tools, OUT)
    env["ET_LIBRARIES"] = str(OUT)
    run(["cargo", "build", "--locked", "--release", "--target", TARGET,
         "--target-dir", target, "-p", "et-android"], cwd=CORE, env=env)
    lib = OUT / "libet_android.so"
    shutil.copyfile(target / TARGET / "release" / lib.name, lib)
    run([cc, "-std=c17", "-D_GNU_SOURCE", "-Wall", "-Wextra", "-Werror", "-fPIE", "-pie", "-Os",
             "-Wl,-z,max-page-size=16384,-z,relro,-z,now", "-s", ROOT / "native/tun.c", "-o", OUT / "libettun.so"])
    for binary in sorted(OUT.glob("*.so")):
        run([tools / "bin/llvm-strip", "--strip-all", binary])
        if str(Path.home()).encode() + b"/" in binary.read_bytes():
            raise RuntimeError(f"Local build path found in {binary.name}")
    manifest = dict(abi=ABI, version=VERSION, revision=REV, archive=SHA, tunnels=tunnel_sources,
                    patches={p.name: digest(p) for p in sorted((ROOT / "native").glob("*.patch"))},
                    sha256={p.name: digest(p) for p in sorted(OUT.glob("*.so"))})
    (OUT.parent.parent / "upstream.json").write_text(json.dumps(manifest, indent=2) + "\n")


if __name__ == "__main__":
    build()
