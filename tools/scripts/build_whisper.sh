#!/usr/bin/env bash
# Build whisper.cpp's command-line program (whisper-cli) for the CPU, and the decode16k helper,
# outside the source tree: into $LIBRETTO_DATA/build/whisper.cpp (default <repo>/data/build/whisper.cpp).
#
#   tools/scripts/build_whisper.sh
#
# Needs gcc/g++ and CMake >= 3.14. If cmake is not on PATH, set CMAKE=/path/to/cmake.
# No CUDA, no SDL, no GPU: the phone runs on the CPU, and so do these measurements.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
repo="$(cd "$here/../.." && pwd)"
src="$repo/third_party/whisper.cpp"
data="${LIBRETTO_DATA:-$repo/data}"
out="$data/build/whisper.cpp"

if [[ ! -f "$src/CMakeLists.txt" ]]; then
    echo "whisper.cpp source missing; run: git submodule update --init third_party/whisper.cpp" >&2
    exit 1
fi

cmake_bin="${CMAKE:-}"
if [[ -z "$cmake_bin" ]]; then
    if command -v cmake >/dev/null; then
        cmake_bin="$(command -v cmake)"
    elif [[ -x "$HOME/.local/share/distillpod-tools/sdk/cmake/3.22.1/bin/cmake" ]]; then
        cmake_bin="$HOME/.local/share/distillpod-tools/sdk/cmake/3.22.1/bin/cmake"
    else
        echo "cmake not found; set CMAKE=/path/to/cmake" >&2
        exit 1
    fi
fi

revision="$(git -C "$src" rev-parse HEAD)"
echo "whisper.cpp $revision -> $out"
mkdir -p "$out"

"$cmake_bin" -S "$src" -B "$out" \
    -DCMAKE_BUILD_TYPE=Release \
    -DBUILD_SHARED_LIBS=OFF \
    -DGGML_CUDA=OFF -DGGML_VULKAN=OFF -DGGML_METAL=OFF -DGGML_OPENMP=ON \
    -DWHISPER_BUILD_TESTS=OFF -DWHISPER_BUILD_SERVER=OFF -DWHISPER_SDL2=OFF -DWHISPER_CURL=OFF \
    -DWHISPER_BUILD_EXAMPLES=ON
"$cmake_bin" --build "$out" --target whisper-cli -j "$(nproc)"

gcc -O2 -std=c99 -I"$src/examples" -o "$out/bin/decode16k" "$repo/tools/scripts/decode16k.c" -lm -lpthread -ldl

# Record what was built, so the recognition tool can check the binary matches the submodule.
printf '%s\n' "$revision" > "$out/REVISION"
echo "built: $out/bin/whisper-cli and $out/bin/decode16k (revision $revision)"
