"""Reproducible Android build of the optional external SOCKS uplink (Hev 2.21.0)."""
from pathlib import Path
import hashlib
import os
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
CACHE = ROOT / ".work/dep"
SRC = ROOT / ".work/hev"
DEPS = [
    ("hev-socks5-tunnel", ".", "74a76b9eca60f34b72f333f8664d353a0c9adf20", "bc46e073388c585ebfcdeda7620034264dd8e518ab322cfb2287a2a7abd46821"),
    ("hev-socks5-core", "src/core", "d9c3901151692cd890f4a441f84d7c9cdb84540a", "a2565b7e09d02b89d9b4743964fc26adea8035fe128a0617105d161a358de33b"),
    ("hev-task-system", "third-part/hev-task-system", "9d9ecaeda89b063111def23cce37c4737a5c177d", "5ba7a77697ba1b4f90c462a08a2bf81bb4f10378bc7be5e78ba9cabe05f35022"),
    ("lwip", "third-part/lwip", "8115cd6150ab32500db3d4d8bd8ad7ec6648534c", "464e1e5f3755b18024dc5e049d557cf3ce497c8bf5ad4aba683444f3f0368f45"),
    ("yaml", "third-part/yaml", "0c82efd10dc67b9e7f159d2c7f5d1dc3c1b5bc11", "f61eb7e3b3365c8173fc7cb7e6e9e8aa22cb7e35edf7e5247f7f27d1531a7d14")
]


def fetch():
    CACHE.mkdir(exist_ok=True, parents=True)
    stamp = SRC / ".pinned"
    digest = hashlib.sha256(Path(__file__).read_bytes()).hexdigest()
    if stamp.is_file() and stamp.read_text() == digest:
        return
    if SRC.exists():
        shutil.rmtree(SRC)
    for name, dest, rev, sha in DEPS:
        path = CACHE / f"{name}-{rev}.tgz"
        if not path.is_file():
            with tempfile.NamedTemporaryFile(dir=CACHE, delete=False) as f:
                subprocess.run(["curl", "-fsSL", "--retry", "4", "--max-time", "180",
                                f"https://codeload.github.com/heiher/{name}/tar.gz/{rev}", "-o", f.name], check=True)
                Path(f.name).replace(path)
        if hashlib.sha256(path.read_bytes()).hexdigest() != sha:
            raise RuntimeError(f"{name}: source hash mismatch")
        (SRC / dest).mkdir(exist_ok=True, parents=True)
        subprocess.run(["tar", "-xzf", str(path), "--strip-components", "1"], cwd=SRC / dest, check=True)
    # The app uses the C API. Don't build the unrelated sample Android JNI class.
    (SRC / "src/hev-jni.c").unlink()
    stamp.write_text(digest)


def build(ndk, tools, out):
    fetch()
    subprocess.run([str(ndk / "ndk-build"), "-j" + os.environ.get("CARGO_BUILD_JOBS", "3"),
                    f"APP_ABI={out.name}", "APP_PLATFORM=android-26", f"NDK_PROJECT_PATH={SRC}",
                    f"APP_BUILD_SCRIPT={SRC}/Android.mk", f"NDK_APPLICATION_MK={SRC}/Application.mk",
                    f"REV_ID={DEPS[0][2][:10]}", f"APP_CFLAGS=-Os -ffile-prefix-map={ROOT}=/src",
                    "hev-socks5-tunnel"], cwd=SRC, check=True)
    lib = "libhev-socks5-tunnel.so"
    subprocess.run([str(tools / "bin/llvm-strip"), "-o", str(out / lib), str(SRC / "obj/local" / out.name / lib)], check=True)
    return {name: rev for name, _, rev, _ in DEPS}
