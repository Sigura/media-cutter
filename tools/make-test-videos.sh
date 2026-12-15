#!/usr/bin/env bash
# Test videos for the device checks (todo §14, section 3): the frame number is burned into every
# frame, so frame N in the frame table, the preview and the saved file can be compared by eye.
# 600 frames at 30 fps (20 s); frames 300–329 are black (limited-range Y = 16) for the blank check.
# Usage: tools/make-test-videos.sh [OUT_DIR]   (default: build/test-videos)
# Copy to a device with: adb push OUT_DIR/. /sdcard/Movies/cutter-tests/
set -euo pipefail
REPO="$(cd "$(dirname "$0")/.." && pwd)"
OUT="${1:-$REPO/build/test-videos}"
FONT="${FONT:-/usr/share/fonts/truetype/dejavu/DejaVuSansMono-Bold.ttf}"
command -v ffmpeg >/dev/null || { echo "make-test-videos: ffmpeg not found" >&2; exit 1; }
[ -f "$FONT" ] || { echo "make-test-videos: font $FONT not found (set FONT=...)" >&2; exit 1; }
mkdir -p "$OUT"

SRC="testsrc2=size=1280x720:rate=30:duration=20"
VF="drawbox=enable='between(n,300,329)':color=black:t=fill,drawtext=fontfile=$FONT:text='%{frame_num}':start_number=0:fontsize=200:fontcolor=white:box=1:boxcolor=black@0.6:x=(w-tw)/2:y=(h-th)/2"
AUD="sine=frequency=440:sample_rate=48000:duration=20"
run() {
  echo "make-test-videos: $1" >&2
  ffmpeg -hide_banner -loglevel error -y -f lavfi -i "$SRC" -f lavfi -i "$AUD" -vf "$VF" "${@:2}" "$OUT/$1"
}

# H.264 with B-frames (3 between references), a keyframe every 2 s.
run frames-h264-bframes.mp4 -c:v libx264 -preset fast -bf 3 -g 60 -pix_fmt yuv420p -c:a aac -b:a 128k -movflags +faststart
# Matroska with AC-3 sound (decoded by the FFmpeg extension in the preview; Transformer may not).
run frames-ac3.mkv -c:v libx264 -preset fast -bf 3 -g 60 -pix_fmt yuv420p -c:a ac3 -b:a 192k
# WebM: VP9 and Opus.
run frames-vp9.webm -c:v libvpx-vp9 -b:v 2M -g 60 -deadline realtime -cpu-used 8 -pix_fmt yuv420p -c:a libopus
# MPEG-TS: H.264 with B-frames and AAC; the first timestamp isn't zero (1.4 s).
run frames-h264.ts -c:v libx264 -preset fast -bf 3 -g 60 -pix_fmt yuv420p -c:a aac -b:a 128k -output_ts_offset 1.4
# 4K HEVC 10-bit with a long GOP (10 s), for decoders at once, 10-bit analysis and scrubbing.
SRC="testsrc2=size=3840x2160:rate=30:duration=20" \
  run frames-hevc-4k-10bit.mp4 -c:v libx265 -preset ultrafast -x265-params keyint=300:bframes=3:log-level=error -pix_fmt yuv420p10le -tag:v hvc1 -c:a aac
ls -la "$OUT"
