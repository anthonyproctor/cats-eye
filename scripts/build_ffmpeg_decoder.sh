#!/usr/bin/env bash
# 1.29: rebuilds the native half of the FFmpeg audio decoder (ffmpeg-decoder/src/main/jniLibs/*/libffmpegJNI.so).
# The .so files are committed, so an ordinary ./gradlew build needs no NDK; run this only to change FFmpeg or the
# decoder list, then commit the new .so files and update ffmpeg-decoder/README.md (versions and SHA-256).
#
#   scripts/build_ffmpeg_decoder.sh [work dir, default ~/Documents/cats-eye-ffmpeg-build]
#
# What it builds, pinned so the output can be rebuilt (the LGPL asks that the library can be rebuilt and relinked):
#   - Media3 1.11.1 (androidx/media, tag 1.11.1, commit 8c6678b6): ffmpeg_jni.cc and the Java in ffmpeg-decoder.
#   - FFmpeg release/6.0 (6.0.2, commit 573f2b81), the version Media3 recommends. Configured LGPL only: no
#     --enable-gpl, no --enable-nonfree. Only the decoders listed in DECODERS; no demuxers, no network, no programs.
#   - Android NDK r28c (28.2.13676358), API 26 (the app's minSdk), arm64-v8a and armeabi-v7a, 16 KB page aligned.
# It also checks that the committed Java matches Media3 1.11.1 byte for byte.
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT=$(pwd)
WORK="${1:-$HOME/Documents/cats-eye-ffmpeg-build}"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
NDK="$SDK/ndk/28.2.13676358"
MEDIA3_TAG=1.11.1
MEDIA3_COMMIT=8c6678b657ede1e7883fc164ef73ed483c7796c3
FFMPEG_BRANCH=release/6.0
FFMPEG_COMMIT=573f2b81ebd97da81def2ba762e81b0328547004
API=26
# DTS (dca), Dolby Digital (ac3), Dolby Digital Plus and its Atmos carriage (eac3), and Dolby TrueHD (truehd).
DECODERS=(ac3 eac3 dca truehd)
OUT="$ROOT/ffmpeg-decoder/src/main/jniLibs"
JAVA_DIR="$ROOT/ffmpeg-decoder/src/main/java/androidx/media3/decoder/ffmpeg"

[[ -d "$NDK" ]] || { echo "NDK r28c not found at $NDK (sdkmanager \"ndk;28.2.13676358\")" >&2; exit 1; }
case "$(uname -s)" in Darwin) HOST=darwin-x86_64 ;; *) HOST=linux-x86_64 ;; esac
TC="$NDK/toolchains/llvm/prebuilt/$HOST/bin"
mkdir -p "$WORK"

fetch() { # fetch <dir> <url> <ref> <commit>
  if [[ ! -d "$WORK/$1/.git" ]]; then git clone -q --depth 1 --branch "$3" "$2" "$WORK/$1"; fi
  local have; have=$(git -C "$WORK/$1" rev-parse HEAD)
  [[ "$have" == "$4" ]] || { echo "$1 is at $have, expected $4" >&2; exit 1; }
}
fetch media3 https://github.com/androidx/media.git "$MEDIA3_TAG" "$MEDIA3_COMMIT"
fetch ffmpeg https://github.com/FFmpeg/FFmpeg.git "$FFMPEG_BRANCH" "$FFMPEG_COMMIT"
EXT="$WORK/media3/libraries/decoder_ffmpeg/src/main"

for f in "$JAVA_DIR"/*.java; do
  cmp -s "$f" "$EXT/java/androidx/media3/decoder/ffmpeg/$(basename "$f")" || { echo "$(basename "$f") differs from Media3 $MEDIA3_TAG" >&2; exit 1; }
done

JOBS=$(sysctl -n hw.ncpu 2>/dev/null || nproc)
opts=(--target-os=android --enable-static --disable-shared --disable-doc --disable-programs --disable-everything
      --disable-avdevice --disable-avformat --disable-swscale --disable-postproc --disable-avfilter --disable-symver
      --disable-network --disable-autodetect --disable-debug --enable-swresample --disable-v4l2-m2m --disable-vulkan
      --nm="$TC/llvm-nm" --ar="$TC/llvm-ar" --ranlib="$TC/llvm-ranlib" --strip="$TC/llvm-strip")
for d in "${DECODERS[@]}"; do opts+=("--enable-decoder=$d"); done

build_abi() { # build_abi <abi> <ffmpeg arch> <cpu> <clang triple> [extra configure args...]
  local abi=$1 arch=$2 cpu=$3 triple=$4; shift 4
  local prefix="$WORK/out/$abi"
  ( cd "$WORK/ffmpeg"
    make distclean >/dev/null 2>&1 || true
    ./configure --prefix="$prefix" --arch="$arch" --cpu="$cpu" --cross-prefix="$TC/$triple$API-" \
      --extra-cflags="-ffile-prefix-map=$WORK/ffmpeg=ffmpeg" "${opts[@]}" "$@" >/dev/null
    grep -q '#define CONFIG_GPL 0' config.h || { echo "FFmpeg configured as GPL" >&2; exit 1; }
    grep -q '#define CONFIG_NONFREE 0' config.h || { echo "FFmpeg configured as nonfree" >&2; exit 1; }
    # The configure line (with this machine's paths) is compiled into the library; replace it with a pointer.
    sed -i.bak 's|^#define FFMPEG_CONFIGURATION .*|#define FFMPEG_CONFIGURATION "see ffmpeg-decoder/README.md in Cats Eye"|' config.h
    make -j"$JOBS" >/dev/null
    make install-libs install-headers >/dev/null )
  mkdir -p "$OUT/$abi"
  "$TC/$triple$API-clang++" -shared -fPIC -O2 -std=c++11 -fvisibility=hidden -fvisibility-inlines-hidden \
    -ffile-prefix-map="$EXT/jni=jni" -I"$prefix/include" "$EXT/jni/ffmpeg_jni.cc" \
    "$prefix/lib/libswresample.a" "$prefix/lib/libavcodec.a" "$prefix/lib/libavutil.a" \
    -llog -landroid -lm -static-libstdc++ -Wl,-Bsymbolic -Wl,--exclude-libs,ALL -Wl,--gc-sections -Wl,--no-undefined -Wl,-z,max-page-size=16384 \
    -Wl,--build-id=none -o "$OUT/$abi/libffmpegJNI.so"
  "$TC/llvm-strip" --strip-unneeded "$OUT/$abi/libffmpegJNI.so"
}
build_abi arm64-v8a aarch64 armv8-a aarch64-linux-android
build_abi armeabi-v7a arm armv7-a armv7a-linux-androideabi --extra-ldflags=-Wl,--fix-cortex-a8

if strings "$OUT"/*/libffmpegJNI.so | grep -E "/(Users|home)/" >/dev/null; then
  echo "a built library holds a home-directory path" >&2; exit 1
fi
( cd "$OUT" && shasum -a 256 */libffmpegJNI.so && ls -l */libffmpegJNI.so )
