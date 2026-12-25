# SPDX-License-Identifier: GPL-3.0-only
"""Stage immutable submodule snapshots and apply LiteCast's existing patch set."""
import os
from pathlib import Path
import subprocess as sp
import sys
import tarfile

root = Path(__file__).resolve().parents[2]
cpp = root / "app/src/main/cpp"
out = root / "legacy/build/native"
out.mkdir(parents=True, exist_ok=True)
for module in ("ffmpeg", "UxPlay", "libplist"):
    src = cpp / "third_party" / module
    dest = out / module
    rev = sp.check_output(["git", "-C", src, "rev-parse", "HEAD"], text=True).strip()
    locked = sp.check_output(["git", "-C", root, "ls-tree", "HEAD", src.relative_to(root).as_posix()], text=True).split()[2]
    if rev != locked:
        sys.exit(f"Expected {module} at {locked}, run git submodule update --init")
    if not dest.is_dir():
        archive = out / (module + ".tar")
        sp.run(["git", "-c", "core.autocrlf=false", "-C", src, "archive", "-o", archive, "HEAD"], check=True)
        with tarfile.open(archive) as tf:
            tf.extractall(dest, filter="data")
        archive.unlink()
        (dest / ".revision").write_text(rev)
    if not (dest / ".revision").exists() or (dest / ".revision").read_text() != rev:
        sys.exit(f"Please clean {dest} and rebuild")
ux = out / "UxPlay"
patches = sorted((cpp / "patches/UxPlay").glob("*.patch"))
if not (ux / ".patched").exists():
    for patch in patches:
        sp.run(["git", "-c", "core.autocrlf=false", "apply", "--unidiff-zero", "-"],
               input=patch.read_bytes().replace(b"\r\n", b"\n"),
               cwd=ux, check=True, env=dict(os.environ, GIT_CEILING_DIRECTORIES=str(out)))
    (ux / ".patched").touch()
sp.run([sys.executable, root / "tools/prepare_uxplay.py", ux / "lib", out / "patched"], check=True)
