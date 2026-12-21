#!/bin/sh
# Build an optional ARM64 JNI library. Third-party sources and binaries stay in .local.
set -eu
cd "$(dirname "$0")/.."
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
mkdir -p .local/inference
archive=.local/inference/llama-b6000.tar.gz
if [ ! -f "$archive" ]; then
    timeout 90 curl -fsSL --max-time 85 https://codeload.github.com/ggml-org/llama.cpp/tar.gz/refs/tags/b6000 -o "$archive" < /dev/null
fi
test "$(timeout 20 shasum -a 256 "$archive" < /dev/null | cut -d ' ' -f1)" = 9be103102d597a9820a525158f91d349ba84e19e12a9177bd591b67c82d2fc0f
timeout 30 tar -xzf "$archive" -C .local/inference < /dev/null
ndk="$ANDROID_HOME/ndk/28.2.13676358"
src=.local/inference/llama.cpp-b6000
out=.local/inference/android
# __FILE__ in native diagnostics survives stripping. Keep it relative to the checkout.
source_map="-ffile-prefix-map=$(pwd -P)=."
# Use the revision in the verified b6000 archive. Its default is the enclosing Git project.
timeout 60 cmake -S "$src" -B "$out" -G Ninja \
 -DLLAMA_BUILD_NUMBER=6000 -DLLAMA_BUILD_COMMIT=4762ad7 \
 -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a \
 "-DCMAKE_C_FLAGS:STRING=\"$source_map\"" "-DCMAKE_CXX_FLAGS:STRING=\"$source_map\"" \
 -DANDROID_PLATFORM=android-28 -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF \
 -DCMAKE_POSITION_INDEPENDENT_CODE=ON -DGGML_NATIVE=OFF -DGGML_OPENMP=OFF -DGGML_LLAMAFILE=OFF \
 -DLLAMA_BUILD_COMMON=OFF -DLLAMA_BUILD_TOOLS=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF \
 -DGGML_CPU_ARM_ARCH=armv8-a -DCMAKE_POLICY_VERSION_MINIMUM=3.5 < /dev/null
timeout 420 cmake --build "$out" --target llama -j 5 < /dev/null
host=$(uname -s | tr '[:upper:]' '[:lower:]')
bin="$ndk/toolchains/llvm/prebuilt/$host-x86_64/bin"
lib=.local/inference/jni/arm64-v8a
mkdir -p "$lib" .local/inference/assets
timeout 90 "$bin/aarch64-linux-android28-clang++" -shared -std=c++17 -O3 -static-libstdc++ \
    "$source_map" \
    -fPIC -fvisibility=hidden -I"$src/include" -I"$src/ggml/include" launcher/src/main/cpp/inference.cpp \
    -L"$out/src" -L"$out/ggml/src" -Wl,--start-group -lllama -lggml -lggml-cpu -lggml-base \
    -Wl,--end-group -llog -landroid -latomic -Wl,-z,max-page-size=16384 -Wl,--no-undefined \
    -Wl,-soname,libandromancer.so -o "$lib/libandromancer.so" < /dev/null
timeout 10 "$bin/llvm-strip" --strip-unneeded "$lib/libandromancer.so" < /dev/null
cp "$src/LICENSE" .local/inference/assets/llama-license.txt
