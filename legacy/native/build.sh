#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# Linux x86_64, Android NDK r23c, Python >= 3.12, Perl, make and a host C compiler.
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to the absolute path of NDK r23c}"
export NDK_BIN="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"
test -x "$NDK_BIN/clang"
grep -Eq 'Pkg.Revision[[:space:]]*=[[:space:]]*23\.2\.8568313' "$ANDROID_NDK_HOME/source.properties" || {
    echo 'Use NDK 23.2.8568313 for API 16' >&2
    exit 1
}
python3 legacy/native/stage.py
cd legacy/build/native
fetch() {
    local name="$1" url="$2" digest="$3"
    if [[ ! -f "$name" ]]; then
        curl --proto '=https' --proto-redir '=https' -fL --retry 3 -o "$name.part" "$url"
        printf '%s  %s\n' "$digest" "$name.part" | sha256sum -c -
        mv "$name.part" "$name"
    else
        printf '%s  %s\n' "$digest" "$name" | sha256sum -c -
    fi
}
fetch openssl-3.4.4.tar.gz \
    https://github.com/openssl/openssl/releases/download/openssl-3.4.4/openssl-3.4.4.tar.gz \
    7bdf55ac20f2779e99e5eca306f824fad2b37dee5a06cc35ed5a8b85a6060010
fetch oboe-1.9.3.aar \
    https://dl.google.com/dl/android/maven2/com/google/oboe/oboe/1.9.3/oboe-1.9.3.aar \
    5125d71f037e187c61d1b214eff9422723496d78136552fe90198f9077e0ae3b
tar -xzf openssl-3.4.4.tar.gz
unzip -oq oboe-1.9.3.aar 'prefab/modules/oboe/*' -d oboe
export OPENSSL_SRC="$PWD/openssl-3.4.4" FFMPEG_SRC="$PWD/ffmpeg"
bash ../../native/dependencies.sh crypto
bash ../../native/dependencies.sh audio
python3 ../../native/link.py --ndk "$ANDROID_NDK_HOME" --openssl "$OPENSSL_SRC"
