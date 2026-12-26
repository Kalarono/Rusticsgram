#!/usr/bin/env bash
# Run only after check_profiles.sh on the isolated, disposable emulator.
set -euo pipefail
app=io.rustics.gram.benchmark
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
[[ -n "$(adb shell pm path "$app")" ]]
work=$(mktemp -d "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/rustics-story.XXXXXXXX")
trap 'rm -f -- "$work/landscape.mp4" "$work/reference.mp4" "$work/output.mp4"; rmdir -- "$work"' EXIT
base=/sdcard/Android/data/$app/files

# A moving pattern, one silent audio track and an independent HEVC reference.
ffmpeg -v error -f lavfi -i testsrc2=size=480x270:rate=30 -f lavfi -i anullsrc=r=44100:cl=mono \
    -t 2.4 -c:v libx264 -preset ultrafast -threads 2 -c:a aac -movflags +faststart "$work/landscape.mp4"
ffmpeg -v error -f lavfi -i testsrc2=size=720x1280:rate=30 -t 2.4 -an -c:v libx265 \
    -x265-params 'keyint=30:min-keyint=30:scenecut=0:bframes=0:pools=2:log-level=error' \
    -preset ultrafast -threads 2 -tag:v hvc1 -movflags +faststart "$work/reference.mp4"

start_probe() {
    adb shell am start -W -S -n "$app/io.rustics.gram.BenchmarkActivity" --es storyProbe "$1" > /dev/null
    pid=$(adb shell pidof -s "$app" | tr -d '\r')
    [[ "$pid" =~ ^[0-9]+$ ]]
    for i in {1..120}; do
        logs=$(adb logcat --pid="$pid" -d -s RusticsStory:I)
        if grep -Eq 'READY|DONE|FAIL' <<< "$logs"; then break; fi
        sleep 1
    done
    printf '%s\n' "$logs"
    if ! grep -Fq "$2" <<< "$logs" || grep -Fq 'FAIL' <<< "$logs"; then
        adb logcat -b crash --pid="$pid" -d | tail -40 >&2 || true
        exit 1
    fi
}

start_probe prepare READY
adb push "$work/landscape.mp4" "$base/landscape.mp4"
adb push "$work/reference.mp4" "$base/reference.mp4"
start_probe check DONE
grep -Fq 'secure=true decoded=true expired=true' <<< "$logs"
grep -Fq 'reference=true noAudio=true' <<< "$logs"
if grep -Fq 'export=true audio=true' <<< "$logs"; then
    adb pull "$base/output.mp4" "$work/output.mp4"
    ffprobe -v error -select_streams v:0 -show_entries stream=codec_name,width,height \
        -of csv=p=0 "$work/output.mp4" | grep -Fx 'hevc,720,1280'
    ffprobe -v error -select_streams a:0 -show_entries stream=codec_name \
        -of csv=p=0 "$work/output.mp4" | grep -Fx aac
else
    grep -Fq 'noEncoder=true export=false' <<< "$logs"
fi
