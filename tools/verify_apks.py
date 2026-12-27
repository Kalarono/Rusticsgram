"""Check the installable preview set without starting or modifying any device."""
import hashlib
import os
from pathlib import Path
import re
import struct
import subprocess
import sys
import zipfile
import zlib

from engine import digest, expected_library

ROOT = Path(__file__).resolve().parents[1]
SDK = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
BUILD = Path(SDK) / "build-tools" / "36.0.0" if SDK else None


def run(name, *args):
    if BUILD is None:
        sys.exit("Set ANDROID_HOME first")
    suffix = (".bat" if name == "apksigner" else ".exe") if os.name == "nt" else ""
    proc = subprocess.run([str(BUILD / (name + suffix)), *args], stdout=subprocess.PIPE,
                          stderr=subprocess.STDOUT, text=True, errors="replace")
    if proc.returncode:
        sys.exit(proc.stdout[-1800:])
    return proc.stdout


PAGE_SIZE = 16384
ABI_ELF = {"armeabi-v7a": (1, 40), "arm64-v8a": (2, 183), "x86": (1, 3), "x86_64": (2, 62)}
PAGE_SIZE_ABIS = {"arm64-v8a", "x86_64"}
DEFAULT_ABIS = ("arm64-v8a", "armeabi-v7a", "x86", "x86_64")


def validate_elf(stream, size, abi="arm64-v8a"):
    """Validate an ABI's little-endian shared object and 64-bit load alignment."""
    try:
        elf_class, expected_machine = ABI_ELF[abi]
    except KeyError:
        raise ValueError(f"unsupported ABI: {abi}") from None
    is_64 = elf_class == 2
    header_size, expected_phsize = (64, 56) if is_64 else (52, 32)
    header = stream.read(header_size)
    if len(header) != header_size or header[:7] != b"\x7fELF" + bytes((elf_class, 1, 1)):
        raise ValueError(f"expected a little-endian ELF{elf_class * 32} header")
    fields = struct.unpack("<16sHHIQQQIHHHHHH" if is_64 else "<16sHHIIIIIHHHHHH", header)
    _, kind, machine, version, _, phoff, _, _, ehsize, phsize, phnum, *_ = fields
    if (kind, machine, version, ehsize, phsize) != (3, expected_machine, 1, header_size, expected_phsize):
        raise ValueError(f"expected an {abi} shared object with valid program headers")
    if not 0 < phnum < 0xffff or phoff < header_size or phoff + phnum * phsize > size:
        raise ValueError("invalid or truncated program header table")
    stream.seek(phoff)
    loads = 0
    for _ in range(phnum):
        entry = stream.read(phsize)
        if len(entry) != phsize:
            raise ValueError("truncated program header")
        if is_64:
            kind, _, offset, address, _, filesz, memsz, align = struct.unpack("<IIQQQQQQ", entry)
        else:
            kind, offset, address, _, filesz, memsz, _, align = struct.unpack("<IIIIIIII", entry)
        if kind != 1:  # PT_LOAD
            continue
        loads += 1
        if filesz > memsz or offset + filesz > size or address + memsz > 1 << (64 if is_64 else 32):
            raise ValueError("invalid PT_LOAD file range")
        if align and (align & (align - 1) or (address - offset) % align):
            raise ValueError("PT_LOAD has invalid power-of-two alignment or incongruent offset/address")
        if abi in PAGE_SIZE_ABIS and align < PAGE_SIZE:
            raise ValueError("PT_LOAD requires power-of-two alignment >= 16 KiB and congruent offset/address")
    if not loads:
        raise ValueError("no PT_LOAD segments")


def stored_data_offset(archive, info):
    """Read the local ZIP header, whose extra field can differ from the central one."""
    fp = archive.fp
    if fp is None:
        raise ValueError("closed ZIP archive")
    position = fp.tell()
    try:
        fp.seek(info.header_offset)
        header = fp.read(30)
        if len(header) != 30:
            raise ValueError("truncated local ZIP header")
        fields = struct.unpack("<4s5H3I2H", header)
        if fields[0] != b"PK\x03\x04" or fields[3] != info.compress_type:
            raise ValueError("invalid local ZIP header")
        return info.header_offset + 30 + fields[9] + fields[10]
    finally:
        fp.seek(position)


def verify_native_pages(archive, abi):
    # 16 KiB page-size support applies to 64-bit libraries. Legacy packaging
    # compresses libraries, which are extracted and need no ZIP alignment.
    seen = set()
    for info in archive.infolist():
        if not (info.filename.startswith(f"lib/{abi}/") and info.filename.endswith(".so")):
            continue
        try:
            if info.filename in seen:
                raise ValueError("duplicate library entry")
            seen.add(info.filename)
            if abi in PAGE_SIZE_ABIS and info.compress_type == zipfile.ZIP_STORED:
                if stored_data_offset(archive, info) % PAGE_SIZE:
                    raise ValueError("uncompressed library is not ZIP-aligned to 16 KiB")
            elif info.compress_type not in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED):
                raise ValueError("unsupported ZIP compression")
            with archive.open(info) as stream:
                validate_elf(stream, info.file_size, abi)
        except (ValueError, OSError, EOFError, RuntimeError, zipfile.BadZipFile, struct.error, zlib.error) as error:
            raise ValueError(f"{info.filename}: {error}") from error


def verify_push_receivers(apk):
    tree = run("aapt", "dump", "xmltree", str(apk), "AndroidManifest.xml")
    receivers = re.findall(r"^([ ]*)E: receiver\b[^\n]*\n((?:\1[ ]+A: [^\n]*\n)+)", tree, re.M)
    attributes = {
        name: attrs
        for _, attrs in receivers
        for name in re.findall(r'android:name[^=]*="([^"]+)"', attrs)
    }
    embedded = attributes.get("io.rustics.gram.EmbeddedDistributor", "")
    fcm = attributes.get("org.unifiedpush.android.embedded_fcm_distributor.impl.FirebaseReceiver", "")
    if not re.search(r"android:exported[^=]*=\(type 0x12\)0x0(?:\s|$)", embedded):
        sys.exit(f"{apk}: embedded registration receiver must be private")
    if 'com.google.android.c2dm.permission.SEND' not in fcm:
        sys.exit(f"{apk}: missing sender permission on FCM receiver")


def verify(flavor, abi, build_type):
    apk = ROOT / f"app/build/outputs/apk/{flavor}/{build_type}/app-{flavor}-{abi}-{build_type}.apk"
    signature = run("apksigner", "verify", "--verbose", "--print-certs", str(apk))
    if "Verified using v2 scheme (APK Signature Scheme v2): true" not in signature:
        sys.exit(f"Missing APK v2 signature in {apk}")
    signer = next(s for s in signature.splitlines() if s.startswith("Signer #1 certificate SHA-256 digest:"))
    manifest = run("aapt", "dump", "badging", str(apk))
    for required in ["package: name='io.rustics.gram'", "sdkVersion:'23'", "targetSdkVersion:'36'",
                     "android.permission.INTERNET", "android.permission.RECORD_AUDIO",
                     "android.permission.POST_NOTIFICATIONS", "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
                     "name='android.permission.FOREGROUND_SERVICE'"]:
        if required not in manifest:
            sys.exit(f"{apk}: missing {required}")
    for forbidden in ["application-debuggable", "android.permission.FOREGROUND_SERVICE_CAMERA", "android.permission.READ_CONTACTS",
                      "android.permission.READ_EXTERNAL_STORAGE", "android.permission.WRITE_EXTERNAL_STORAGE",
                      "android.permission.READ_MEDIA_", "android.permission.MANAGE_EXTERNAL_STORAGE"]:
        if forbidden in manifest:
            sys.exit(f"{apk}: unexpected {forbidden}")
    native = {"libtdjson.so", "librustics.so"}
    for permission in ["FOREGROUND_SERVICE_MICROPHONE", "CAMERA"]:
        present = f"name='android.permission.{permission}'" in manifest
        if present != (flavor == "calls"):
            sys.exit(f"{apk}: check {permission} for {flavor}")
    if flavor == "calls":
        native.add("libntgcalls.so")
    verify_push_receivers(apk)
    with zipfile.ZipFile(apk) as archive:
        actual = {name for name in archive.namelist() if name.startswith("lib/") and name.endswith(".so")}
        if actual != {f"lib/{abi}/{name}" for name in native}:
            sys.exit(f"Unexpected native libraries in {apk}: {actual}")
        try:
            verify_native_pages(archive, abi)
        except ValueError as error:
            sys.exit(f"{apk}: {error}")
        if digest(archive.read(f"lib/{abi}/libtdjson.so")) != expected_library(abi):
            sys.exit(f"TDLib binary differs from selected pin in {apk}")
    with apk.open("rb") as f:
        checksum = hashlib.file_digest(f, "sha256").hexdigest()
    print(f"{apk.name}: {apk.stat().st_size/1048576:.2f} MiB   SHA256 {checksum}")
    return signer


if __name__ == "__main__":
    import argparse

    parser = argparse.ArgumentParser()
    parser.add_argument("--release", action="store_true")
    parser.add_argument("abis", nargs="*", help=argparse.SUPPRESS)
    parser.add_argument("--abis", dest="selected_abis", nargs="+")
    options = parser.parse_args()
    abis = options.selected_abis or options.abis or DEFAULT_ABIS
    build_type = "release" if options.release else "preview"
    signatures = {verify(flavor, abi, build_type) for abi in abis for flavor in ["lite", "calls"]}
    if len(signatures) != 1:
        sys.exit("APK builds signed with different certificates")
