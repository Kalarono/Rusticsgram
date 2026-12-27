"""Verify the selected TDLib binaries and cross-compile Rust."""
import hashlib
import io
import os
from pathlib import Path
import shutil
import subprocess
import sys
import urllib.request
import zipfile

TAG = "tdlib-1.8.71-d18edaa2992e-mithka-93baff483f92-build-fd9a506cd6c4-v2"
RELEASE = "https://github.com/iebb/mithka-tdjson/releases/download/" + TAG
# Independent source builds, pinned separately from the Mithka release.
SOURCE_HASHES = {
    "x86": "1c2a912c93fa921f09f2ac12e789a1c5ed7b64018c0550d4bb86384b2665d7e8",
    "arm64-v8a": "3ba020bd1b601b30a1dad62bc10d32b9076456e202e3c17135458687a27fd154",
    "armeabi-v7a": "f10d916f10053fc781e5c6d2f47276e2417bfe3c4c41f2d78d66e3cb7518f6c2",
}
TARGETS = {
    "x86": ("i686-linux-android",
            "8e51ebfaf507efc33b9ade18cd786127b8bde0ca54532aca1f526e1726d2f6d8",
            SOURCE_HASHES["x86"]),
    "arm64-v8a": ("aarch64-linux-android",
                  "83e84b8c65fe194bc4554ef8ffd8bf25c069b7525fe9f7d2857b7af21fd87c9c",
                  "5569576c5eaeb2385191405169f57742e071c51d2c4b3273e2ba7d6611e3692b"),
    "armeabi-v7a": ("armv7-linux-androideabi",
                    "dccd0a7a32cdb96be826b509c732e43012ee95aafea992b1cb7691ddd74e4e90",
                    "886dca72ce312c3a317c662dc8bfa9a33a59b67165d66887506500087de768c9"),
    "x86_64": ("x86_64-linux-android",
               "8d9b57d55fb671987ee63c0880b97bb232c8f127c4b24bd9de974423c3766731",
               "cf7708583d2aaa194f01106644aef373fa31c558cce9829ec5df2e883c1be01f"),
}


def digest(data):
    return hashlib.sha256(data).hexdigest()


def expected_library(abi):
    if "RUSTICSGRAM_TDLIB_DIR" in os.environ:
        if not os.environ["RUSTICSGRAM_TDLIB_DIR"].strip() or abi not in SOURCE_HASHES:
            raise ValueError(f"Missing source-build directory or unsupported source ABI: {abi}")
        return SOURCE_HASHES[abi]
    return TARGETS[abi][2]


def tdlib(abi, dest):
    expected = expected_library(abi)
    if "RUSTICSGRAM_TDLIB_DIR" in os.environ:
        source = Path(os.environ["RUSTICSGRAM_TDLIB_DIR"]) / abi / "libtdjson.so"
        with source.open("rb") as lib:
            binary = lib.read(64 * 1024 * 1024)
            if lib.read(1) or digest(binary) != expected:
                raise ValueError(f"Source-built TDLib checksum mismatch for {abi}")
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_bytes(binary)
        return
    _, archive_hash, so_hash = TARGETS[abi]
    if dest.exists() and digest(dest.read_bytes()) == so_hash:
        return
    # The upstream release omits 32-bit Intel. Our pinned source build has a flat archive.
    base = ("https://github.com/artkovalsky/Rusticsgram/releases/download/v0.5.0-alpha.6"
            if abi == "x86" else RELEASE)
    filename = f"tdjson-android-{abi}.zip"
    local = Path(__file__).resolve().parents[1] / "build/release-0.5.0-alpha.6" / filename
    with (local.open("rb") if abi == "x86" and local.is_file()
          else urllib.request.urlopen(f"{base}/{filename}", timeout=90)) as response:
        archive = response.read(16 * 1024 * 1024)
    if digest(archive) != archive_hash:
        raise ValueError(f"TDLib archive hash mismatch for {abi}")
    with zipfile.ZipFile(io.BytesIO(archive)) as bundle:
        so = bundle.read("libtdjson.so" if abi == "x86" else f"{abi}/libtdjson.so")
    if digest(so) != so_hash:
        raise ValueError(f"TDLib library hash mismatch for {abi}")
    dest.parent.mkdir(parents=True, exist_ok=True)
    dest.write_bytes(so)


def build(ndk, out, abis):
    host = {"win32": "windows", "darwin": "darwin", "linux": "linux"}[sys.platform]
    tools = Path(ndk) / "toolchains/llvm/prebuilt" / (host + "-x86_64") / "bin"
    for abi in abis:
        target = TARGETS[abi][0]
        dest = Path(out).resolve() / abi
        tdlib(abi, dest / "libtdjson.so")
        env = os.environ.copy()
        env["CARGO_TARGET_" + target.upper().replace("-", "_") + "_LINKER"] = str(
            tools / ("clang.exe" if host == "windows" else "clang"))
        triple = target.replace("armv7-", "armv7a-")
        env["CARGO_ENCODED_RUSTFLAGS"] = "\x1f".join([
            "-Clink-arg=--target=" + triple + "23", "-Clink-arg=-Wl,-z,max-page-size=16384",
            "-Lnative=" + str(dest),
        ])
        subprocess.run(["cargo", "build", "--release", "--lib", "--locked", "--jobs", "2",
                        "--target", target], check=True, env=env)
        cargo_target = Path(env.get("CARGO_TARGET_DIR", "target"))
        shutil.copyfile(cargo_target / target / "release/librustics.so", dest / "librustics.so")


if __name__ == "__main__":
    build(sys.argv[1], sys.argv[2], sys.argv[3:])
