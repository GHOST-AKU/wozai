"""Copy upstream notices from exactly the packages restored for this build."""
import json
from pathlib import Path
import shutil
import sys
import xml.etree.ElementTree as xml

licenses = Path(__file__).resolve().parents[1] / "notices"
known_mit = {
    "HandyControl": "HandyControl.txt",
    "MaterialDesignColors": "MaterialDesignInXamlToolkit.txt",
    "MaterialDesignThemes": "MaterialDesignInXamlToolkit.txt",
    "Microsoft.Xaml.Behaviors.Wpf": "XamlBehaviorsWpf.txt",
    "System.Buffers": "dotnet-maintenance-packages.txt",
    "System.Memory": "dotnet-maintenance-packages.txt",
    "System.Numerics.Vectors": "dotnet-maintenance-packages.txt",
    "System.Runtime.CompilerServices.Unsafe": "dotnet-maintenance-packages.txt",
}

assets, output = map(Path, sys.argv[1:])
project = json.loads(assets.read_text("utf-8-sig"))
notices = []
for name, details in sorted(project["libraries"].items()):
    if details["type"] != "package":
        continue
    path = next((Path(root) / details["path"] for root in project["packageFolders"]
                 if (Path(root) / details["path"]).is_dir()), None)
    if path is None:
        raise RuntimeError(f"Restored package {name} is unavailable")
    package_id, version = name.split("/")
    archive_notice = output / "notices" / f"{package_id}-{version}"
    metadata = next(path.glob("*.nuspec"))
    tree = xml.parse(metadata)
    license_entry = tree.find(".//{*}license")
    repository = tree.find(".//{*}repository")
    license_hint = license_entry.text if license_entry is not None else ""
    candidates = {metadata}
    if license_entry is not None and license_entry.get("type") == "file":
        candidates.add(path / license_hint)
    elif license_hint == "MIT" and package_id in known_mit:
        candidates.add(licenses / known_mit[package_id])
    candidates.update(file for file in path.iterdir() if file.is_file() and
                      file.name.lower().startswith(("license", "notice", "thirdparty", "copying")))
    for file in candidates:
        archive_notice.mkdir(parents=True, exist_ok=True)
        shutil.copy2(file, archive_notice / file.name)
    notices.append(f"{name} • {license_hint} • {'' if repository is None else repository.get('url', '')}")

if notices:
    (output / "notices" / "PACKAGES.txt").write_text("\n".join(notices) + "\n", "utf-8")
