"""Verify GitHub's asset bytes and release state before or after publication."""
import hashlib
import json
from pathlib import Path
import sys

manifest_path, assets_dir, sha, expected_draft = sys.argv[1:]
manifest = json.loads(Path(manifest_path).read_text())
files = {path.name: path for path in Path(assets_dir).iterdir() if path.is_file()}
assert manifest["isDraft"] == (expected_draft == "true"), manifest["url"]
assert manifest["isPrerelease"], manifest["url"]
assert manifest["targetCommitish"] == sha, manifest["targetCommitish"]
by_name = {asset["name"]: asset for asset in manifest["assets"]}
assert set(by_name) == set(files), (list(by_name), list(files))
for name in sorted(files):
    path = files[name]
    asset = by_name[name]
    with path.open("rb") as handle:
        expected = "sha256:" + hashlib.file_digest(handle, "sha256").hexdigest()
    assert asset["digest"] == expected, (name, asset["digest"])
    assert asset["size"] == path.stat().st_size, name
    print(f'{asset["name"]}: {asset["size"]} bytes — verified')
print(manifest["url"])
