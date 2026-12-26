# SPDX-License-Identifier: GPL-3.0-only
"""Build ARMv7 for API 16. Uses the same UxPlay sources, patches and audio engine as :app."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import platform
import shutil
import subprocess as sp
import sys

p = argparse.ArgumentParser()
p.add_argument("--ndk", type=Path, required=True)
p.add_argument("--openssl", type=Path, required=True)
args = p.parse_args()
root = Path(__file__).resolve().parents[2]
cpp = root / "app/src/main/cpp"
out = root / "legacy/build/native"
ndk = args.ndk.resolve()
prebuilt = ndk / "toolchains/llvm/prebuilt" / (platform.system().lower() + "-x86_64")
exe = ".exe" if sys.platform == "win32" else ""
def tool(name):
    return str(prebuilt / "bin" / (name + exe))

ux = out / "UxPlay/lib"
plist = out / "libplist"
oboe = out / "oboe/prefab/modules/oboe"
liboboe = oboe / "libs/android.armeabi-v7a/liboboe.so"
libcpp = prebuilt / "sysroot/usr/lib/arm-linux-androideabi/libc++_shared.so"
# Refuse to produce an APK using a stale audio-only FFmpeg build.
if "&ff_h264_decoder" not in (out/"ff-av/libavcodec/codec_list.c").read_text():
    sys.exit("Reconfigure FFmpeg with the H.264 decoder before linking the receiver")
# Apply receiver-only changes to a fresh build-local copy even when stage.py
# reuses an already patched UxPlay snapshot. Keep upstream and :app unchanged.
def prepare_mirror():
    text = (ux / "raop_rtp_mirror.c").read_text(encoding="utf-8")
    def replace_once(old, new):
        nonlocal text
        if text.count(old) != 1:
            sys.exit(f"Unexpected UxPlay mirror source near {old[:60]}")
        text = text.replace(old, new, 1)

    replace_once('#include "native_trace.h"', '#include "mirror_metrics.h"')
    replace_once('bool first_packet = true;', 'bool first_packet = true;\n    mirror_metrics_t timing = {0};')
    # Avoid repeated string formatting when verbose packet logging is off.
    replace_once('for (int i = 4; i < 8; i++) {',
                 'if (logger_debug) for (int i = 4; i < 8; i++) {')
    call = ('raop_rtp_mirror->callbacks.video_process(raop_rtp_mirror->callbacks.cls, '
            'raop_rtp_mirror->ntp, &video_data, raop_rtp_mirror->run_id);')
    replace_once(call, 'uint64_t callback_at = mirror_mono_ns();\n                ' + call +
                 '\n                mirror_note_packet(&timing, ntp_timestamp_remote, ntp_timestamp_local, callback_at);')
    # The receiver never uses the raw client report. Consume the packet but
    # don't parse and leak a plist every second or emit arbitrary sender XML.
    start = text.index('            case 0x05:\n')
    end = text.index('            default:\n', start)
    if text[start:end].count('plist_from_bin(') != 1 or 'video_process(' in text[start:end]:
        sys.exit('Unexpected UxPlay client report handler')
    text = text[:start] + '            case 0x05: break;\n' + text[end:]
    (out / "patched" / "raop_rtp_mirror.c").write_text(text, encoding="utf-8")

prepare_mirror()

obj = out / "obj"
obj.mkdir(exist_ok=True)
sources = [ux / (n + ".c") for n in """
airplay_video byteutils compat crypto fairplay_playfair http_request http_response logger
mirror_buffer netutils pairing raop_buffer raop_ntp raop_rtp srp utils
llhttp/api llhttp/http llhttp/llhttp playfair/hand_garble playfair/modified_md5
playfair/omg_hax playfair/playfair playfair/sap_hash
""".split()]
sources += [out / "patched" / n for n in ("httpd.c", "raop.c", "raop_rtp_mirror.c")]
sources += [plist / (n + ".c") for n in """
src/base64 src/bplist src/bytearray src/hashtable src/jplist src/jsmn src/oplist src/out-default
src/out-limd src/out-plutil src/plist src/ptrarray src/time64 src/xplist libcnary/cnary
libcnary/node libcnary/node_list
""".split()]
sources += [cpp / n for n in (
    "android_dnssd_shim.c", "android_raop_callbacks.c", "android_jni_thread.c",
    "native_trace.c", "native_bridge.cpp", "audio_engine.cpp")]
sources.append(root / "legacy/native/software_avc.cpp")
includes = [root / "legacy/native", cpp, ux, ux/"llhttp", ux/"playfair", plist/"include", plist/"src", plist/"libcnary/include",
            out/"ssl/include", args.openssl.resolve()/"include",
            out/"ff-av", out/"ffmpeg", oboe/"include"]
flags = ["--target=armv7a-linux-androideabi16", "-march=armv7-a", "-mfpu=vfpv3-d16",
         "-fPIC", "-Os", "-ffunction-sections", "-fdata-sections", "-DANDROID", "-DNDEBUG",
         "-D__STDC_CONSTANT_MACROS", "-DPLIST_210", "-DTARGET_RT_LITTLE_ENDIAN=1",
         "-D_GNU_SOURCE", "-DHAVE_STRNDUP", '-DPACKAGE_VERSION="2.6.0"',
         f"-ffile-prefix-map={root}=.", "-Wno-macro-redefined"]
flags += ["-I" + str(path) for path in includes]

def compile_source(source):
    cxx = source.suffix == ".cpp"
    path = obj / (source.name + ".o")
    cc = tool("clang++" if cxx else "clang")
    standard = "-std=c++17" if cxx else "-std=gnu17"
    result = sp.run([cc, standard, *flags, "-c", source, "-o", path],
                    stdout=sp.PIPE, stderr=sp.STDOUT, text=True, errors="replace")
    if result.returncode:
        print(source.name, result.stdout, flush=True)
        return None
    return path

if __name__ == "__main__":
    with ThreadPoolExecutor(max_workers=6) as pool:
        objects = list(pool.map(compile_source, sources))
    if None in objects:
        sys.exit("Native compilation failed")
    dest = out / "libs/armeabi-v7a"
    dest.mkdir(exist_ok=True, parents=True)
    so = dest / "libairplay_native.so"
    sp.run([tool("clang++"), "--target=armv7a-linux-androideabi16", "-shared", "-nostdlib++",
            "-Wl,--no-undefined,--gc-sections,--exclude-libs,ALL,--hash-style=both,-soname,libairplay_native.so",
            *objects, out/"ssl/libcrypto.a", out/"ff-av/libavcodec/libavcodec.a", out/"ff-av/libavutil/libavutil.a",
            liboboe, libcpp, "-latomic", "-lm", "-ldl", "-llog", "-landroid", "-lEGL", "-lGLESv2", "-o", so], check=True)
    for lib in (liboboe, libcpp):
        shutil.copyfile(lib, dest / lib.name)
    for binary in dest.glob("*.so"):
        sp.run([tool("llvm-strip"), "--strip-unneeded", binary], check=True)
    print("Native libraries ready:", dest)
