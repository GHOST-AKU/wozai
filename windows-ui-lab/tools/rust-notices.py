"""Stage the locked Windows crate inventory and upstream license texts."""
import json
from pathlib import Path
import shutil
import subprocess
import sys

manifest, output = map(Path, sys.argv[1:])
metadata = json.loads(subprocess.check_output([
    "cargo", "metadata", "--locked", "--format-version=1", "--filter-platform=x86_64-pc-windows-msvc",
    "--manifest-path", str(manifest),
]))
active = {node["id"] for node in metadata["resolve"]["nodes"]}
notices = output / "notices"
notices.mkdir(parents=True, exist_ok=True)
inventory = []
for package in sorted(metadata["packages"], key=lambda item: (item["name"], item["version"])):
    if package["id"] not in active or package["source"] is None:
        continue
    name = f'{package["name"]}-{package["version"]}'
    inventory.append(f'{name} | {package["license"] or ""} | {package["repository"] or ""}')
    root = Path(package["manifest_path"]).parent
    files = {path for path in root.iterdir() if path.is_file() and
             path.name.lower().startswith(("license", "notice", "copying", "copyright"))}
    if (root / "LICENSES").is_dir():
        files.update(path for path in (root / "LICENSES").rglob("*") if path.is_file())
    if package["license_file"]:
        files.add(root / package["license_file"])
    for file in files:
        target = notices / name / file.name
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(file, target)
(notices / "CRATES.txt").write_text("\n".join(inventory) + "\n", encoding="utf-8")
shutil.copy2(manifest.with_name("Cargo.lock"), notices / "Cargo.lock")
