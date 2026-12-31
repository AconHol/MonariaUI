#!/usr/bin/env bash
# Runs the USB stream (android/playback/src/main/cpp/qiny/UsbIsoStream.cpp) on this computer against a pretended DAC.
set -euo pipefail
cd "$(dirname "$0")/../android/playback/src"
out="${XDG_CACHE_HOME:-$HOME/.cache}/ink-music-build"
mkdir -p "$out"
clang++ -std=c++20 -g -O1 -Wall -Wextra ${SANITIZE:+-fsanitize=$SANITIZE} -I main/cpp/qiny -Wl,--wrap=ioctl,--wrap=poll \
    main/cpp/qiny/UsbIsoStream.cpp test/cpp/UsbIsoStreamTest.cpp -pthread -o "$out/usb-stream-test"
"$out/usb-stream-test"
