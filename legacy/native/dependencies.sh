#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# Run from a writable build directory. NDK_BIN, OPENSSL_SRC, FFMPEG_SRC are POSIX paths.
set -eu
export PATH="$NDK_BIN:$PATH"
export CC='clang --target=armv7a-linux-androideabi16'
export AR=llvm-ar RANLIB=llvm-ranlib NM=llvm-nm
export CFLAGS="-Os -fPIC -ffunction-sections -fdata-sections -march=armv7-a -mfpu=vfpv3-d16"
export LC_ALL=C
case "$1" in
  crypto)
    mkdir -p ssl && cd ssl
    # Avoid relying on a host-specific NDK shell driver (Windows ships .cmd files).
    if [ ! -f Makefile ]; then
      perl "$OPENSSL_SRC/Configure" linux-generic32 no-shared no-asm no-dso no-module \
          no-async no-tests no-ui-console no-engine -D__ANDROID_API__=16 -D_FILE_OFFSET_BITS=32
    fi
    make -j8 build_generated
    make -j8 libcrypto.a
    ;;
  audio)
    mkdir -p ff-av && cd ff-av
    if [ ! -f ffbuild/config.mak ]; then
      sh "$FFMPEG_SRC/configure" --target-os=android --arch=arm --cpu=armv7-a \
        --enable-cross-compile --host-cc="${HOSTCC:-cc}" --cc="$CC" --ar=llvm-ar --ranlib=llvm-ranlib \
        --nm=llvm-nm --strip=llvm-strip --disable-x86asm --enable-runtime-cpudetect --enable-neon --enable-pic \
        --disable-all --enable-static --disable-shared --disable-debug --disable-network \
        --disable-autodetect --disable-doc --enable-avcodec --enable-swscale --enable-decoder=alac,aac,h264
    fi
    make -j8 libavcodec/libavcodec.a libswscale/libswscale.a libavutil/libavutil.a
    ;;
  *) exit 1 ;;
esac
