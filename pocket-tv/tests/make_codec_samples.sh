#!/bin/bash
# These generated test patterns contain no third-party media.
set -eu
cd "$(dirname "$0")/../src/main/assets"
mkdir -p decoder
cd decoder
video() {
    ffmpeg -y -loglevel error -f lavfi -i smptebars=size=1280x720:rate=15 \
        -frames:v 12 -an -pix_fmt yuv420p -g 12 -threads 1 -fflags +bitexact -flags:v +bitexact "$@"
}
audio() {
    ffmpeg -y -loglevel error -f lavfi -i sine=frequency=520:sample_rate=48000:duration=0.25 \
        -ac 2 -b:a 64k -fflags +bitexact -flags:a +bitexact "$@"
}
video -c:v libx264 -preset veryfast -bf 0 avc.mp4
video -c:v libvpx-vp9 -cpu-used 8 -b:v 0 -crf 38 -lag-in-frames 0 vp9.webm
video -c:v libaom-av1 -cpu-used 8 -b:v 0 -crf 39 -lag-in-frames 0 av1.mp4
audio -c:a aac aac.m4a
audio -c:a libopus opus.webm
for sample in avc.mp4 vp9.webm av1.mp4 aac.m4a opus.webm; do
    ffmpeg -loglevel error -xerror -i "$sample" -f null -
    ffprobe -loglevel error -count_frames -select_streams 0 -show_entries stream=codec_name,nb_read_frames,pix_fmt -of csv "$sample"
done
