#!/usr/bin/env python3
"""Package only the native executable, documentation, license and completions."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess
import sys
import tarfile
import tomllib
import zipfile

root = Path(__file__).resolve().parents[1]
version = tomllib.loads((root / "Cargo.toml").read_text())["package"]["version"]
subprocess.run([sys.executable, str(root.parent / "tools/version.py"), "--check"], check=True)
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--binary", type=Path, help="Path to a prebuilt standalone executable")
args = parser.parse_args()
system = platform.system()
windows = system == "Windows"
exe = (args.binary or root / "target" / "release" / ("nearbyim.exe" if windows else "nearbyim")).resolve()
if system == "Darwin":
    subprocess.run(["lipo", str(exe), "-verify_arch", "arm64", "x86_64"], check=True)
    subprocess.run(["codesign", "--verify", "--strict", str(exe)], check=True)
    target = "macos-universal"
else:
    target = "windows-x64" if windows else "linux-x64"
name = f"nearbyim-terminal-{version}-{target}"
dist = root / "target" / "dist"
stage = root / "target" / "package" / name
if stage.exists():
    shutil.rmtree(stage)
stage.mkdir(parents=True, exist_ok=True)
dist.mkdir(parents=True, exist_ok=True)
if subprocess.check_output([str(exe), "--version"], text=True).split()[-1] != version:
    raise SystemExit("Executable version differs from Cargo.toml; rebuild before packaging")
shutil.copy2(exe, stage / ("nearbyim.exe" if windows else "nearbyim"))
info={"schema":1,"version":version,"git_commit":subprocess.check_output(["git","rev-parse","HEAD"],cwd=root,text=True).strip(),"rustc":subprocess.check_output(["rustc","--version"],text=True).strip(),"platform":platform.platform(),"executable_sha256":hashlib.sha256(exe.read_bytes()).hexdigest(),"workflow_run_id":os.environ.get("GITHUB_RUN_ID"),"target":target}
(stage / "BUILD_INFO.json").write_text(json.dumps(info,indent=2)+"\n",encoding="utf-8")
for source, target in [(root / "README.md", "README.md"), (root / "README.zh-CN.md", "README.zh-CN.md"), (root / "../LICENSE", "LICENSE"), (root / "THIRD_PARTY.md", "THIRD_PARTY.md")]:
    shutil.copy2(source, stage / target)
licenses = [sys.executable, str(root / "tools" / "licenses.py")]
if system == "Darwin":
    licenses += ["--target", "aarch64-apple-darwin", "--target", "x86_64-apple-darwin"]
subprocess.run(licenses, check=True)
shutil.copytree(root / "target" / "licenses", stage / "licenses", dirs_exist_ok=True)
for shell in ["bash", "zsh", "fish", "powershell"]:
    output = subprocess.check_output([str(exe), "completions", shell])
    (stage / f"nearbyim.{shell}").write_bytes(output)
if windows:
    archive = dist / f"{name}.zip"
    # Registry sources can retain Unix-epoch mtimes, older than ZIP's 1980 limit.
    with zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED, strict_timestamps=False) as package:
        for file in sorted(stage.rglob("*")):
            if file.is_file():
                package.write(file, f"{name}/{file.relative_to(stage).as_posix()}")
else:
    archive = dist / f"{name}.tar.gz"
    with tarfile.open(archive, "w:gz") as package:
        package.add(stage, arcname=name)
digest = hashlib.sha256(archive.read_bytes()).hexdigest()
(archive.with_name(archive.name + ".sha256")).write_text(f"{digest}  {archive.name}\n", encoding="ascii")
print(f"{archive.name}: {archive.stat().st_size} bytes; executable: {exe.stat().st_size} bytes; SHA-256 {digest}")
