"""Make comparable, auditable x64 bundles and exercise them before upload."""
import argparse
from contextlib import contextmanager
import hashlib
import json
from pathlib import Path
import platform
import shutil
import subprocess
from tempfile import TemporaryDirectory
import zipfile

import smoke
from chat_scene import write_scene

LAB = Path(__file__).resolve().parents[1]
ROOT = LAB.parent
LIMIT = 30_000_000

VARIANTS = {
    "wpf48": (".NET Framework 4.8 (Windows)", True),
    "wpf-ui": (".NET Framework 4.8 (Windows)", True),
    "wpf-mica": (".NET Framework 4.8 (Windows); Windows 11 backdrop", True),
    "wpf-material": (".NET Framework 4.8 (Windows)", True),
    "wpf-net10": (".NET 10 Desktop Runtime, bundled", True),
    "winforms": (".NET Framework 4.8 (Windows)", True),
    "win32": ("Win32, Direct2D, DirectWrite and WIC (Windows)", True),
    "avalonia-aot": ("Native AOT, Skia and ANGLE, bundled", False),
    "qt-widgets": ("Qt and MSVC redistributables, bundled", False),
    "qt-quick": ("Qt, QML, and MSVC redistributables, bundled", False),
    "electron": ("Chromium and Node.js, bundled", False),
    "handycontrol": (".NET Framework 4.8 (Windows); HandyControl 3.5.1", True),
    "slint": ("Slint 1.19.1 software renderer; embedded Rust Mesh", True),
}
CHAT_VARIANTS = {"handycontrol", "slint"}


def digest(path):
    with path.open("rb") as data:
        return hashlib.file_digest(data, "sha256").hexdigest()


def directory_bytes(path):
    return sum(file.stat().st_size for file in path.rglob("*") if file.is_file())


def archive(directory, output):
    with zipfile.ZipFile(output, "w", zipfile.ZIP_DEFLATED, compresslevel=6, strict_timestamps=False) as bundle:
        for file in sorted(directory.rglob("*")):
            if file.is_file():
                bundle.write(file, f"{directory.name}/{file.relative_to(directory).as_posix()}")


@contextmanager
def extract_terminal(archive_path, stage, embedded):
    with TemporaryDirectory(prefix="wozai-ui-peer-core-") as temporary:
        core = Path(temporary) if embedded else stage / "core"
        with zipfile.ZipFile(archive_path) as supplied:
            for item in supplied.infolist():
                # This is the exact Terminal artifact from this repository.
                if item.is_dir():
                    continue
                parts = item.filename.split("/")[1:]
                if not parts or any(part in ("", ".", "..") or ":" in part or "\\" in part for part in parts):
                    raise ValueError("Unexpected path in Terminal package")
                destination = core.joinpath(*parts)
                destination.parent.mkdir(parents=True, exist_ok=True)
                with supplied.open(item) as source, destination.open("wb") as dest:
                    shutil.copyfileobj(source, dest)
        info = json.loads((core / "BUILD_INFO.json").read_text("utf-8"))
        if info["executable_sha256"] != digest(core / "nearbyim.exe"):
            raise AssertionError("Terminal executable differs from build manifest")
        yield core, info


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("variant", choices=VARIANTS)
    parser.add_argument("build", type=Path)
    parser.add_argument("core", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--iscc", type=Path)
    args = parser.parse_args()
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    name = f"WoZai-UI-Lab-{args.variant}-windows-x64"
    stage = LAB / "stage" / name
    archive_path = output / (name + ".zip")
    if stage.exists():
        shutil.rmtree(stage)
    shutil.copytree(args.build, stage, ignore=shutil.ignore_patterns("*.pdb", "*.lib", "*.exp", "*.ilk"))
    shutil.copy2(LAB / "README.md", stage / "README.md")
    shutil.copy2(ROOT / "LICENSE", stage / "LICENSE")
    assets = stage / "assets"
    assets.mkdir()
    shutil.copy2(LAB / "shared" / "scene.txt", assets)
    shutil.copy2(ROOT / "apple/App/Assets.xcassets/AppIcon.appiconset/icon-128.png", assets / "wozai.png")
    if args.variant in CHAT_VARIANTS:
        write_scene(assets)
    embedded = args.variant == "slint"
    with extract_terminal(args.core, stage, embedded) as (core, info):
        validate_package(args, output, name, stage, archive_path, core, info, embedded)


def validate_package(args, output, name, stage, archive_path, core, info, embedded):
    runtime, eligible = VARIANTS[args.variant]
    source_commit = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    report = {
        "variant": args.variant,
        "source_commit": source_commit,
        "core_commit": source_commit if embedded else info["git_commit"],
        "core_sha256": None if embedded else info["executable_sha256"],
        "core_installed_bytes": None if embedded else directory_bytes(core),
        "mesh_embedded": embedded, "test_peer_commit": info["git_commit"],
        "test_peer_sha256": info["executable_sha256"], "windows_runner": platform.platform(),
        "runtime": runtime, "portable": {}, "smoke": {"status": "not run"},
    }

    def save():
        (output / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", "utf-8")

    try:
        archive(stage, archive_path)
        with zipfile.ZipFile(archive_path) as bundle:
            report["largest_files"] = [
                {"path": file.filename.split("/", 1)[1], "installed_bytes": file.file_size,
                 "compressed_bytes": file.compress_size}
                for file in sorted(bundle.infolist(), key=lambda item: item.file_size, reverse=True)[:10]
            ]
        portable = report["portable"]
        portable.update(filename=archive_path.name, download_bytes=archive_path.stat().st_size,
                        installed_bytes=directory_bytes(stage), sha256=digest(archive_path))
        portable["under_30mb"] = max(portable["download_bytes"], portable["installed_bytes"]) <= LIMIT
        save()
        extended = args.variant in CHAT_VARIANTS
        report["smoke"] = smoke.run(stage / "WozaiUiLab.exe", output,
                                    native_buttons=args.variant == "win32",
                                    chat_preview=extended, peer_exe=core / "nearbyim.exe")
        portable["included"] = portable["under_30mb"] and eligible
        if extended:
            # Keep a working test build for inspection even when it misses the size target.
            portable["available_for_testing"] = True
        if args.iscc:
            with tempfile_installer(args.iscc, stage, output, name) as (installer, installed):
                report["installer"] = {
                    "filename": installer.name, "download_bytes": installer.stat().st_size,
                    "installed_bytes": directory_bytes(installed), "sha256": digest(installer),
                }
                install_report = report["installer"]
                install_report["under_30mb"] = max(install_report["download_bytes"], install_report["installed_bytes"]) <= LIMIT
                install_report["smoke"] = smoke.run(installed / "WozaiUiLab.exe", output / "installed")
                install_report["included"] = install_report["under_30mb"] and eligible
                if not install_report["included"]:
                    installer.unlink()
    except Exception as error:
        if report["smoke"]["status"] != "passed":
            report["smoke"] = {"status": "failed", "error": str(error)}
        raise
    finally:
        save()
        if not (report["portable"].get("included") or report["portable"].get("available_for_testing")):
            archive_path.unlink(missing_ok=True)
        if not report.get("installer", {}).get("included"):
            (output / f"{name}-Setup.exe").unlink(missing_ok=True)


@contextmanager
def tempfile_installer(iscc, stage, output, name):
    subprocess.run([str(iscc), f"/DSourceDir={stage}", f"/DOutDir={output}", f"/DOutputName={name}-Setup",
                    str(LAB / "tools" / "installer.iss")], check=True)
    installer = output / f"{name}-Setup.exe"
    with TemporaryDirectory(prefix="wozai-ui-lab-installed-") as temporary:
        installed = Path(temporary) / "program"
        subprocess.run([str(installer), "/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART",
                        f"/DIR={installed}"], check=True, timeout=90)
        try:
            yield installer, installed
        finally:
            subprocess.run([str(installed / "unins000.exe"), "/VERYSILENT", "/SUPPRESSMSGBOXES",
                            "/NORESTART"], check=True, timeout=45)


if __name__ == "__main__":
    main()
