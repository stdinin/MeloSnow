"""Apply only reviewed source changes to the pinned, generated Android tree."""
from pathlib import Path
import os
import re
import shutil
import subprocess
import sys

def _patch_sort_key(path: Path) -> tuple[int, str]:
    match = re.match(r"^(\d+)-", path.name)
    return (int(match.group(1)) if match else sys.maxsize, path.name)

root = Path(__file__).resolve().parents[1]
dest = Path(sys.argv[1]).resolve()
gradle = dest / "android/app/build.gradle.kts"
old = 'applicationId = "com.lladlam.melox.android"'
source = gradle.read_text()
if source.count(old) != 1:
    raise SystemExit("MeloX applicationId changed, review the upstream pin")
source = source.replace(old, 'applicationId = "io.github.stdinin.melosnow"')
old_universal = "isUniversalApk = false"
if source.count(old_universal) != 1:
    raise SystemExit("MeloX isUniversalApk setting changed, review the upstream pin")
source = source.replace(
    old_universal,
    'isUniversalApk = providers.gradleProperty("meloxUniversalApk").orNull?.toBoolean()'
    ' ?: (providers.gradleProperty("meloxEmulator").orNull != "true")',
)
gradle.write_text(source)
apply_env = {**os.environ, "GIT_CEILING_DIRECTORIES": str(root)}
for patch in sorted((root / "patches").glob("*.patch"), key=_patch_sort_key):
    subprocess.run(["git", "apply", "--no-index", str(patch)], cwd=dest, env=apply_env, check=True)
if (root / "overlay").exists():
    shutil.copytree(root / "overlay", dest, dirs_exist_ok=True)
# Launcher icon: white rounded square + black note, no black background.
# API 26+ uses the vector adaptive icon from the overlay; drop the stale
# raster foregrounds (whole artwork incl. black background) and generate
# legacy mipmap PNGs for API 24-25 from the same outline.
sys.path.insert(0, str(root / "tools"))
from launcher_icon import write_legacy_icons

res = dest / "android/app/src/main/res"
for stale in ("drawable-nodpi/ic_launcher_adaptive_foreground.png",
              "drawable-nodpi/ic_launcher_foreground.png"):
    (res / stale).unlink(missing_ok=True)
write_legacy_icons(res)
