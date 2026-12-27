#!/usr/bin/env bash
# The README screenshots in docs/images: the real screens rendered on the JVM (Robolectric + Roborazzi,
# app/src/test/.../ReadmeScreenshots.kt) with colourful test animations made by ffmpeg.
# Usage: tools/readme-screenshots.sh
set -euo pipefail
REPO="$(cd "$(dirname "$0")/.." && pwd)"
MEDIA="$REPO/app/build/readme-media"
command -v ffmpeg >/dev/null || { echo "readme-screenshots: ffmpeg not found" >&2; exit 1; }
mkdir -p "$MEDIA" "$REPO/docs/images"

# Five 3-second scenes, so the scene detector finds five groups.
gif() {
  local out="$1" size="$2"
  shift 2
  echo "readme-screenshots: $out" >&2
  local inputs=() n=0
  for src in "$@"; do
    inputs+=(-f lavfi -t 3 -i "$src=size=$size:rate=10")
    n=$((n + 1))
  done
  local chain=""
  for i in $(seq 0 $((n - 1))); do chain+="[$i:v]"; done
  ffmpeg -hide_banner -loglevel error -y "${inputs[@]}" -filter_complex \
    "${chain}concat=n=$n:v=1:a=0,split[a][b];[a]palettegen=stats_mode=diff[p];[b][p]paletteuse=dither=bayer" \
    "$MEDIA/$out"
}
gif scenes.gif 480x270 testsrc2 mandelbrot smptehdbars rgbtestsrc testsrc
gif left.gif 360x640 mandelbrot testsrc2
gif right.gif 360x640 smptehdbars testsrc

echo "readme-screenshots: rendering" >&2
cd "$REPO"
./gradlew :app:testDebugUnitTest -Pscreenshots --tests 'com.mediacutter.ReadmeScreenshots'
ls -la "$REPO/docs/images"
