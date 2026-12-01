#!/usr/bin/env bash
# Turns the clips and screenshots of `npm run record:walkthrough` into the committed media:
#   docs/assets/walkthrough/issuance.mp4   the whole walkthrough (embedded in the documentation)
#   docs/assets/walkthrough/issuance.gif   the same, faster and smaller (shown in the README)
#   docs/assets/walkthrough/NN-*.png       optimised screenshots
#
# ffmpeg, pngquant and oxipng run in a throwaway container that sees only the working directory, so nothing
# is installed on this machine. Usage (from docs/): ./scripts/render-walkthrough.sh
set -euo pipefail

work="${WALKTHROUGH_DIR:-/tmp/registerwerk-walkthrough}"
out="$(cd "$(dirname "$0")/.." && pwd)/assets/walkthrough"
image="alpine:3.23@sha256:469c9ea410b9215eaee7976ba6c0639039b444be8e5d638f7abbada189971eb2"
# The GIF plays this much faster than the video, to keep the README light.
gif_speed="${WALKTHROUGH_GIF_SPEED:-1.6}"

[ -s "$work/clips.txt" ] || { echo "No clips in $work; run 'npm run record:walkthrough' first." >&2; exit 1; }

docker run --rm -i --name rw-sandbox-walkthrough-media -v "$work:/work" -e "GIF_SPEED=$gif_speed" "$image" sh -s <<'INNER'
set -eu
apk add --quiet --no-progress ffmpeg pngquant oxipng
cd /work
rm -rf out parts && mkdir -p out parts
: > parts/list.txt
while read -r clip; do
  part="parts/${clip%.webm}.mp4"
  ffmpeg -nostdin -loglevel error -i "$clip" -vf "scale=1440:900:flags=lanczos,fps=25,format=yuv420p" \
    -c:v libx264 -preset slow -crf 27 -an "$part"
  echo "file '${part#parts/}'" >> parts/list.txt
done < clips.txt
ffmpeg -nostdin -loglevel error -f concat -safe 0 -i parts/list.txt -c copy -movflags +faststart out/issuance.mp4
ffmpeg -nostdin -loglevel error -i out/issuance.mp4 -filter_complex \
  "setpts=PTS/${GIF_SPEED},fps=8,scale=960:-1:flags=lanczos,split[a][b];[a]palettegen=max_colors=160:stats_mode=diff[p];[b][p]paletteuse=dither=none:diff_mode=rectangle" \
  -loop 0 out/issuance.gif
for png in screenshots/*.png; do
  pngquant --quality=65-90 --speed 1 --strip --output "out/$(basename "$png")" "$png"
done
oxipng --quiet -o 4 --strip safe out/*.png
ffprobe -v error -show_entries format=duration -of csv=p=0 out/issuance.mp4 | sed 's/^/video seconds: /'
INNER

mkdir -p "$out"
rm -f "$out"/*.png "$out"/issuance.mp4 "$out"/issuance.gif
cp "$work"/out/* "$out"/
du -ch "$out"/* | sed 's|.*/assets/walkthrough/|  |'
