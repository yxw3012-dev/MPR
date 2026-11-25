from base64 import b64decode
from hashlib import sha1
import json
from pathlib import Path
import subprocess

transfer = Path(".mpr-transfer")
files = json.loads((transfer / "remaining.json").read_text(encoding="utf-8"))
expected = {f["path"]: f for f in files}
offsets = dict.fromkeys(expected, 0)
for batch in sorted(transfer.glob("part-*.json")):
    for part in json.loads(batch.read_text(encoding="utf-8")):
        name = part["path"]
        if name not in expected or part["offset"] != offsets[name]:
            raise ValueError(f"Unexpected payload offset for {name}")
        target = Path(name)
        if target.is_absolute() or ".." in target.parts:
            raise ValueError(f"Unexpected path {name}")
        data = b64decode(part["content"], validate=True)
        target.parent.mkdir(parents=True, exist_ok=True)
        with target.open("wb" if offsets[name] == 0 else "ab") as stream:
            stream.write(data)
        offsets[name] += len(data)

for name, spec in expected.items():
    data = Path(name).read_bytes()
    checksum = sha1(f"blob {len(data)}\0".encode("ascii") + data).hexdigest()
    if len(data) != spec["bytes"] or checksum != spec["sha"]:
        raise ValueError(f"Source checksum mismatch for {name}")
    if spec["mode"] == "100755":
        Path(name).chmod(0o755)
subprocess.run(["git", "add", "-f", "--", *expected], check=True)
subprocess.run(["git", "rm", "-q", "--cached", "-r", "--", ".mpr-transfer", ".github/workflows/import-source-snapshot.yml"], check=True)
print(f"Verified {len(expected)} restored files")
