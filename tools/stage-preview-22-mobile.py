"""Verify the three preview.22 build artifacts and attach them to the matching draft."""
import hashlib
import json
from pathlib import Path
import plistlib
import shutil
import subprocess
import zipfile

TAG = "v0.4.0-preview.22"
VERSION = TAG.removeprefix("v")
MOBILE_SOURCE = "908f517d908ade05065e4be7ead36ae652aa30e3"
MAC_SOURCE = "78ac2004a5d91b76d9973d5d99abf81459d44866"
BUILDS = {
    "android": (47003382047, MOBILE_SOURCE),
    "ios": (47001081966, MOBILE_SOURCE),
    "macos": (46591329949, MAC_SOURCE),
}
inputs = Path("preview-input")
output = Path("preview-release")
output.mkdir(exist_ok=True)


def gh(*args):
    return subprocess.check_output(["gh", *args], text=True)


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def find(platform, filename):
    files = list((inputs / platform).rglob(filename))
    require(len(files) == 1, f"Expected exactly one {platform} input named {filename}")
    return files[0]


def sha256(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


receipt = {"version": VERSION, "build_number": 37, "assets": []}
for platform, (run, commit) in BUILDS.items():
    source = json.loads(gh("api", f"repos/{{owner}}/{{repo}}/actions/runs/{run}"))
    require(source["head_sha"] == commit and source["conclusion"] == "success",
            f"{platform} source workflow is not the successful pinned build")

apk = find("android", f"WoZai-next-{VERSION}-android-arm64.apk")
mesh_manifest = find("android", "android-core-build.json")
mesh_destination = Path("mesh/target/android-core-build.json")
mesh_destination.parent.mkdir(parents=True, exist_ok=True)
shutil.copyfile(mesh_manifest, mesh_destination)
subprocess.run([
    "python3", "tools/verify-android-signature.py", str(apk), "--next",
    "--source-commit", MOBILE_SOURCE, "--output", str(output / "ANDROID_SIGNATURE.json"),
], check=True)
signed_report = json.loads(find("android", "signature.json").read_text())
require(signed_report.get("sha256") == sha256(apk)
        and signed_report.get("source_commit") == MOBILE_SOURCE,
        "Android APK does not match the original signing report")

ipa = find("ios", f"NearbyIM-{VERSION}-ios-ipados-unsigned.ipa")
ios_report = json.loads(find("ios", "verification.json").read_text())
require(ios_report.get("sha256") == sha256(ipa)
        and ios_report.get("source_commit") == MOBILE_SOURCE
        and ios_report.get("signed") is False
        and ios_report.get("device_families") == [1, 2]
        and ios_report.get("version") == VERSION
        and ios_report.get("build") == 37, "iOS IPA does not match the device build report")
with zipfile.ZipFile(ipa) as package:
    require(package.testzip() is None, "Invalid iOS archive CRC")
    info = plistlib.loads(package.read("Payload/NearbyIM.app/Info.plist"))
    require(info.get("CFBundleSupportedPlatforms") == ["iPhoneOS"]
            and set(info.get("UIDeviceFamily", [])) == {1, 2}
            and info.get("CFBundleVersion") == "37"
            and info.get("WOZAI_VERSION") == VERSION
            and "Payload/NearbyIM.app/embedded.mobileprovision" not in package.namelist(),
            "Invalid iPhone/iPad bundle metadata")

mac = find("macos", f"NearbyIM-{VERSION}-macos-universal-adhoc.zip")
subprocess.run(["sha256sum", "--strict", "--check", "SHA256SUMS.txt"], cwd=mac.parent, check=True)
with zipfile.ZipFile(mac) as package:
    require(package.testzip() is None, "Invalid macOS archive CRC")
    info = plistlib.loads(package.read("NearbyIM.app/Contents/Info.plist"))
    embedded = package.read("NearbyIM.app/Contents/Resources/SOURCE_COMMIT.txt").decode().strip()
    require(embedded == MAC_SOURCE and info.get("CFBundleVersion") == "37"
            and info.get("WOZAI_VERSION") == VERSION, "Invalid macOS provenance or version")
require("Signature=adhoc" in find("macos", "macos-signature.txt").read_text(),
        "Missing macOS ad-hoc signing evidence")

for platform, package in (("android", apk), ("ios", ipa), ("macos", mac)):
    run, commit = BUILDS[platform]
    shutil.copyfile(package, output / package.name)
    receipt["assets"].append({"platform": platform, "name": package.name, "bytes": package.stat().st_size,
                              "sha256": sha256(package), "source_commit": commit, "workflow_run": run})

(output / "BUILD_PROVENANCE.json").write_text(json.dumps(receipt, indent=2) + "\n")
shutil.copyfile("LICENSE", output / "LICENSE.txt")
(output / "SHA256SUMS.txt").write_text("".join(
    f"{sha256(path)}  {path.name}\n" for path in sorted(output.iterdir()) if path.name != "SHA256SUMS.txt"
))
draft = json.loads(gh("release", "view", TAG, "--json", "isDraft,isPrerelease,targetCommitish,assets"))
require(draft["isDraft"] and draft["isPrerelease"] and draft["targetCommitish"] == MOBILE_SOURCE,
        "Release must be the pinned pre-release draft")
files = {path.name: path for path in output.iterdir()}
attached = {asset["name"]: asset for asset in draft["assets"]}
require(not set(attached) - files.keys(), "Draft contains unexpected files")
for name, asset in attached.items():
    require(asset["digest"] == f"sha256:{sha256(files[name])}", f"Existing draft asset mismatch for {name}")
missing = sorted(files.keys() - attached.keys())
if missing:
    subprocess.run(["gh", "release", "upload", TAG, *(str(files[name]) for name in missing)], check=True)
uploaded = json.loads(gh("release", "view", TAG, "--json", "assets"))["assets"]
require({asset["name"] for asset in uploaded} == files.keys(), "Incomplete draft upload")
for asset in uploaded:
    path = files[asset["name"]]
    require(asset["size"] == path.stat().st_size and asset["digest"] == f"sha256:{sha256(path)}",
            f"Uploaded hash or size mismatch for {path.name}")
    print(f"{path.name} ({path.stat().st_size} bytes) sha256:{sha256(path)}")
