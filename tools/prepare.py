"""Apply only reviewed source changes to the pinned, generated Android tree."""
from pathlib import Path
import shutil
import subprocess
import sys

root = Path(__file__).resolve().parents[1]
dest = Path(sys.argv[1]).resolve()
gradle = dest / "android/app/build.gradle.kts"
old = 'applicationId = "com.lladlam.melox.android"'
source = gradle.read_text()
if source.count(old) != 1:
    raise SystemExit("MeloX applicationId changed, review the upstream pin")
gradle.write_text(source.replace(old, 'applicationId = "io.github.stdinin.melosnow"'))
for patch in sorted((root / "patches").glob("*.patch")):
    subprocess.run(["git", "apply", "--no-index", str(patch)], cwd=dest, check=True)
if (root / "overlay").exists():
    shutil.copytree(root / "overlay", dest, dirs_exist_ok=True)
