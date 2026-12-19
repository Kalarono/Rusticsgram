"""Check the installable preview set without starting or modifying any device."""
import hashlib
import os
from pathlib import Path
import re
import subprocess
import sys
import zipfile

from engine import TARGETS, digest

ROOT = Path(__file__).resolve().parents[1]
SDK = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
if not SDK:
    sys.exit("Set ANDROID_HOME first")
BUILD = Path(SDK) / "build-tools" / "36.0.0"


def run(name, *args):
    suffix = (".bat" if name == "apksigner" else ".exe") if os.name == "nt" else ""
    proc = subprocess.run([str(BUILD / (name + suffix)), *args], stdout=subprocess.PIPE,
                          stderr=subprocess.STDOUT, text=True, errors="replace")
    if proc.returncode:
        sys.exit(proc.stdout[-1800:])
    return proc.stdout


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
    for forbidden in ["application-debuggable", "android.permission.CAMERA", "android.permission.READ_CONTACTS",
                      "android.permission.READ_EXTERNAL_STORAGE", "android.permission.WRITE_EXTERNAL_STORAGE",
                      "android.permission.READ_MEDIA_", "android.permission.MANAGE_EXTERNAL_STORAGE"]:
        if forbidden in manifest:
            sys.exit(f"{apk}: unexpected {forbidden}")
    native = {"libtdjson.so", "librustics.so"}
    for permission in ["FOREGROUND_SERVICE_MICROPHONE"]:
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
        if digest(archive.read(f"lib/{abi}/libtdjson.so")) != TARGETS[abi][2]:
            sys.exit(f"TDLib binary differs from pinned release in {apk}")
    with apk.open("rb") as f:
        checksum = hashlib.file_digest(f, "sha256").hexdigest()
    print(f"{apk.name}: {apk.stat().st_size/1048576:.2f} MiB   SHA256 {checksum}")
    return signer


if __name__ == "__main__":
    import argparse

    parser = argparse.ArgumentParser()
    parser.add_argument("--release", action="store_true")
    parser.add_argument("abis", nargs="*")
    options = parser.parse_args()
    abis = options.abis or ["arm64-v8a", "armeabi-v7a"]
    build_type = "release" if options.release else "preview"
    signatures = {verify(flavor, abi, build_type) for abi in abis for flavor in ["lite", "calls"]}
    if len(signatures) != 1:
        sys.exit("APK builds signed with different certificates")
