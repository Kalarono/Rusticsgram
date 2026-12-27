"""Exercise the language picker on the disposable offline benchmark emulator."""

import os
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = "io.rustics.gram.benchmark"
ACTIVITY = f"{PACKAGE}/io.rustics.gram.BenchmarkActivity"
DUMP = "/data/local/tmp/rustics-language.xml"


def adb(*args):
    return subprocess.check_output(
        ["adb", "-s", "emulator-5554", *args], timeout=25
    ).decode("utf-8").strip()


def start():
    adb("shell", "am", "start", "-S", "-W", "-n", ACTIVITY, "--ez", "aboutProbe", "true")


def locate(xml, label):
    for node in ET.fromstring(xml).iter("node"):
        if node.get("package") != PACKAGE or node.get("enabled") != "true":
            continue
        if label not in (node.get("content-desc"), node.get("text")):
            continue
        bounds = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
        if bounds:
            left, top, right, bottom = map(int, bounds.groups())
            if left < right and top < bottom:
                return str((left + right) // 2), str((top + bottom) // 2)
    return None


def wait_for(label):
    for attempt in range(5):
        try:
            result = adb("shell", "uiautomator", "dump", DUMP)
        except subprocess.CalledProcessError as error:
            # Android 15's uiautomator can crash while a window is changing.
            # Retry only the read. A failed dump may leave the old XML in place.
            if error.returncode != 139 or attempt == 4:
                raise
            print("uiautomator exited with 139, requesting a fresh hierarchy", flush=True)
            time.sleep(0.5)
            continue
        if DUMP in result:
            point = locate(adb("exec-out", "cat", DUMP), label)
            if point:
                return point
        time.sleep(0.5)
    raise RuntimeError(f"Expected accessible setting {label!r}")


def main():
    if os.getenv("GITHUB_ACTIONS") != "true" or os.getenv("ANDROID_SERIAL") != "emulator-5554":
        raise SystemExit("Run only on the fresh CI benchmark emulator")
    if adb("shell", "getprop", "ro.kernel.qemu") != "1":
        raise SystemExit("Expected an emulator")
    permissions = adb("shell", "dumpsys", "package", PACKAGE)
    if f"Package [{PACKAGE}]" not in permissions or "android.permission.INTERNET" in permissions:
        raise SystemExit("Expected the offline benchmark APK")

    start()
    for current, choice, target in [
        ("Язык, Русский", "English", "Language, English"),
        ("Language, English", "Русский", "Язык, Русский"),
    ]:
        adb("shell", "input", "tap", *wait_for(current))
        adb("shell", "input", "tap", *wait_for(choice))
        wait_for(target)
        start()
        wait_for(target)
        print(f"Language persisted after process restart: {target}", flush=True)


if __name__ == "__main__":
    main()
