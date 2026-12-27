#!/usr/bin/env bash
# The two generated clips are available to Benchmark only, never to release APKs.
set -euo pipefail
app=io.rustics.gram.benchmark
if [[ "${1:-}" == prepare ]]; then
    work=app/src/test/resources/story-probe
    mkdir "$work"
    # A moving pattern, a silent AAC track and an independent HEVC reference.
    ffmpeg -v error -f lavfi -i testsrc2=size=1280x720:rate=30 -f lavfi -i anullsrc=r=44100:cl=mono \
        -t 2.4 -c:v libx264 -b:v 2M -maxrate 3M -bufsize 2M -preset ultrafast -threads 2 \
        -c:a aac -movflags +faststart "$work/landscape.mp4"
    ffmpeg -v error -f lavfi -i testsrc2=size=720x1280:rate=30 -t 2.4 -an -c:v libx265 \
        -x265-params 'keyint=30:min-keyint=30:scenecut=0:bframes=0:pools=2:log-level=error' \
        -preset ultrafast -threads 2 -tag:v hvc1 -movflags +faststart "$work/reference.mp4"
    ffprobe -v error -select_streams v:0 -show_entries stream=codec_name,width,height \
        -of csv=p=0 "$work/reference.mp4" | grep -Fx 'hevc,720,1280'
    ffmpeg -v error -i "$work/reference.mp4" -i "$work/landscape.mp4" -map 0:v:0 -map 1:a:0 \
        -c copy -metadata location=+12.3456-002.0000/ "$work/with-audio.mp4"
    exit
fi

# Run only after check_profiles.sh on the isolated, disposable emulator.
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
[[ -n "$(adb shell pm path "$app")" ]]
adb shell am start -W -S -n "$app/io.rustics.gram.BenchmarkActivity" --ez storyProbe true > /dev/null
pid=$(adb shell pidof -s "$app" | tr -d '\r')
[[ "$pid" =~ ^[0-9]+$ ]]
for i in {1..120}; do
    logs=$(adb logcat --pid="$pid" -d -s RusticsStory:I)
    if grep -Eq 'DONE|FAIL' <<< "$logs"; then break; fi
    sleep 1
done
printf '%s\n' "$logs"
if ! grep -Fq 'DONE' <<< "$logs" || grep -Fq 'FAIL' <<< "$logs"; then
    adb logcat -b crash --pid="$pid" -d | tail -40 >&2 || true
    adb logcat --pid="$pid" -d -s MediaCodec:E Transformer:E AndroidRuntime:E | tail -30 >&2 || true
    exit 1
fi
grep -Fq 'secure=true decoded=true expired=true' <<< "$logs"
grep -Fq 'reference=true noAudio=true' <<< "$logs"
grep -Fq 'remux=true audio=true location=false' <<< "$logs"
grep -Fq 'quality=true audio=true size=960x540' <<< "$logs"
grep -Eq 'export=true audio=true|noEncoder=true export=false' <<< "$logs"
