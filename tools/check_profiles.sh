#!/usr/bin/env bash
# Run only on a fresh CI emulator. Never replace a package on a connected phone.
set -euo pipefail
abi=${1:?expected ABI}
page=${2:?expected page size}
case "$abi" in
    arm64-v8a|x86_64) is64=true ;;
    armeabi-v7a|x86) is64=false ;;
    *) exit 1 ;;
esac
package=io.rustics.gram.benchmark
[[ "${GITHUB_ACTIONS:-}" == true && "${ANDROID_SERIAL:-}" == emulator-5554 ]]
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
[[ -z "$(adb shell pm path "$package")" ]]
tools="$ANDROID_HOME/build-tools/36.0.0"
check_offline_apk() {
    local apk=$1 info
    info=$("$tools/aapt" dump badging "$apk")
    [[ "$info" == "package: name='$package' "* ]]
    if grep -Fq "name='android.permission.INTERNET'" <<< "$info"; then
        echo "This probe requires an isolated APK without INTERNET"; exit 1
    fi
    cert=$("$tools/apksigner" verify --print-certs "$apk" | grep '^Signer #1 certificate SHA-256 digest:')
}

if [[ $# == 4 ]]; then
    baseline=$3
    results=$4
    for flavor in lite calls; do
        sides=(baseline candidate)
        if [[ "$flavor" == calls ]]; then sides=(candidate baseline); fi
        for side in "${sides[@]}"; do
            root=.
            if [[ "$side" == baseline ]]; then root=$baseline; fi
            apk="$root/app/build/outputs/apk/$flavor/benchmark/app-$flavor-$abi-benchmark.apk"
            check_offline_apk "$apk"
            [[ -z "$(adb shell pm path "$package")" ]]
            adb install "$apk"
            python3 tools/release_metrics.py "$results" sample "$abi" "$page" "$side" "$flavor" "$apk"
            # Only the no-INTERNET fixture just installed on this fresh emulator.
            adb shell am force-stop "$package"
            [[ -z "$(adb shell pidof "$package" | tr -d '\r' || true)" ]]
            adb uninstall "$package"
        done
    done
    python3 tools/release_metrics.py "$results" report "$abi" "$page"
    [[ -z "$(adb shell pm path "$package")" ]]
fi

signer=
for flavor in lite calls lite; do
    apk="app/build/outputs/apk/$flavor/benchmark/app-$flavor-$abi-benchmark.apk"
    check_offline_apk "$apk"
    if [[ -z "$signer" ]]; then expected=false; signer="$cert"; else expected=true; fi
    [[ "$signer" == "$cert" ]]
    echo "Testing $flavor $abi, prior profile expected: $expected"
    adb install -r "$apk"
    adb shell am start -W -S -n "$package/io.rustics.gram.BenchmarkActivity"
    pid=$(adb shell pidof -s "$package" | tr -d '\r')
    [[ "$pid" =~ ^[0-9]+$ ]]
    missing=false
    for i in {1..60}; do
        logs=$(adb logcat --pid="$pid" -d -s RusticsBench:I)
        if grep -q 'DONE' <<< "$logs"; then break; fi
        # A failed pidof alone need not mean that the process exited. Take
        # another sample before reporting a missing result, without relaunching.
        if adb shell pidof "$package" | tr -d '\r' | grep -qw "$pid"; then
            missing=false
        elif [[ "$missing" == true ]]; then
            break
        else
            missing=true
        fi
        sleep 1
    done
    printf '%s\n' "$logs"
    if ! grep -q 'DONE' <<< "$logs"; then
        echo "Benchmark incomplete ($flavor $abi, pid=$pid)" >&2
        adb logcat -b crash --pid="$pid" -d | tail -60 >&2 || true
        adb shell dumpsys activity exit-info "$package" | grep -E 'ApplicationExitInfo|reason=|status=' | head -12 >&2 || true
        exit 1
    fi
    grep -Fq "process64=$is64 pageBytes=$page " <<< "$logs"
    grep -Fq "TDLib waitPhone=true isolated=true reuse=true closed=true persisted=$expected " <<< "$logs"
    if [[ "$flavor" == calls ]]; then grep -Fq "NTgCalls protocol=true" <<< "$logs"; fi
    grep -Fq 'chats512 start=' <<< "$logs"
    grep -Fq 'messages96 start=' <<< "$logs"
    if [[ "$flavor" == calls ]]; then
        # Run separately so offer generation cannot affect process or frame measurements.
        adb shell am start -W -S -n "$package/io.rustics.gram.GroupOfferProbe"
        pid=$(adb shell pidof -s "$package" | tr -d '\r')
        [[ "$pid" =~ ^[0-9]+$ ]]
        for i in {1..20}; do
            logs=$(adb logcat --pid="$pid" -d -s RusticsGroup:I)
            if grep -Fq 'RusticsGroup:' <<< "$logs"; then break; fi
            sleep 1
        done
        printf '%s\n' "$logs"
        grep -Fq 'offer=true internet=false micPermission=false cameraPermission=false' <<< "$logs"
    fi
done

# Only the isolated, synthetic benchmark APK installed and verified above.
for restart in false true; do
    adb shell am force-stop "$package"
    [[ -z "$(adb shell pidof "$package" | tr -d '\r' || true)" ]]
    adb shell am start -W -n "$package/io.rustics.gram.BenchmarkActivity" --ez recoveryProbe "$restart"
    pid=$(adb shell pidof -s "$package" | tr -d '\r')
    [[ "$pid" =~ ^[0-9]+$ ]]
    marker='pending=true trimSaved=true'
    if [[ "$restart" == true ]]; then marker='draft=true review=true reconnected=true sends=0 queued=true'; fi
    for i in {1..30}; do
        logs=$(adb logcat --pid="$pid" -d -s RusticsRecovery:I)
        if grep -Fq "$marker" <<< "$logs"; then break; fi
        sleep 1
    done
    printf '%s\n' "$logs"
    if ! grep -Fq "$marker" <<< "$logs"; then
        adb logcat -b crash --pid="$pid" -d | tail -60 >&2 || true
        exit 1
    fi
done
