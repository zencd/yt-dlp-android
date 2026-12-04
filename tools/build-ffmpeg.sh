#!/usr/bin/env bash
# Build the minimal ffmpeg + ffprobe used by the app (arm64-v8a, API 26+).
#
# Both programs are static PIE executables with demuxers, muxers, bitstream
# filters and common audio decoders. The audio decoders are needed to discover
# sample rate/channel count when remuxing MPEG-TS (HLS) files; video decoding,
# encoders and network support are disabled.
#
# Requirements: curl, tar, and Android NDK 26.1 (or set NDK=/path/to/ndk).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
NDK="${NDK:-$HOME/Library/Android/sdk/ndk/26.1.10909125}"
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/darwin-x86_64"
API="${API:-26}"
VERSION="${FFMPEG_VERSION:-9.1}"
WORK="${WORK:-${TMPDIR:-/tmp}/ytdlp-android-ffmpeg}"

if [ ! -x "$TOOLCHAIN/bin/aarch64-linux-android${API}-clang" ]; then
  echo "NDK toolchain not found: $TOOLCHAIN" >&2
  exit 1
fi

mkdir -p "$WORK"
cd "$WORK"
if [ ! -d "ffmpeg-$VERSION" ]; then
  curl -fL "https://ffmpeg.org/releases/ffmpeg-$VERSION.tar.xz" -o ffmpeg.tar.xz
  tar -xf ffmpeg.tar.xz
fi
cd "ffmpeg-$VERSION"

./configure \
  --prefix="$WORK/out" \
  --target-os=android --arch=aarch64 --cpu=armv8-a \
  --enable-cross-compile \
  --sysroot="$TOOLCHAIN/sysroot" \
  --cc="$TOOLCHAIN/bin/aarch64-linux-android${API}-clang" \
  --cxx="$TOOLCHAIN/bin/aarch64-linux-android${API}-clang++" \
  --ar="$TOOLCHAIN/bin/llvm-ar" --nm="$TOOLCHAIN/bin/llvm-nm" \
  --ranlib="$TOOLCHAIN/bin/llvm-ranlib" --strip="$TOOLCHAIN/bin/llvm-strip" \
  --disable-doc --disable-debug --disable-ffplay \
  --disable-avdevice --disable-swscale --disable-swresample \
  --disable-encoders --disable-decoders --disable-filters \
  --enable-decoder=aac,aac_latm,mp2,mp3,ac3,eac3,opus,vorbis,flac \
  --disable-hwaccels --disable-vulkan --disable-indevs --disable-outdevs \
  --disable-network --disable-zlib --disable-bzlib --disable-lzma --disable-iconv \
  --disable-autodetect --disable-sdl2 \
  --enable-static --disable-shared \
  --enable-small \
  --extra-ldflags="-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384" \
  --extra-cflags="-O2"

make -j"$(getconf _NPROCESSORS_ONLN)" ffmpeg ffprobe

"$TOOLCHAIN/bin/llvm-strip" ffmpeg ffprobe
cp ffmpeg "$ROOT/app/src/main/jniLibs/arm64-v8a/libffmpeg.so"
cp ffprobe "$ROOT/app/src/main/jniLibs/arm64-v8a/libffprobe.so"

echo "Installed:"
ls -lh "$ROOT/app/src/main/jniLibs/arm64-v8a/libffmpeg.so" \
  "$ROOT/app/src/main/jniLibs/arm64-v8a/libffprobe.so"
