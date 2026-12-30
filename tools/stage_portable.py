"""Stage the four artifacts of a single Portable FSR builds run after verifying the built revision."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
NATIVE = ROOT / "native"
REPO = "Salt-and-Fries/Salt-s-Anti-Aliasing"
TARGETS = {"ubuntu-22.04": "linux-x86_64", "ubuntu-22.04-arm": "linux-arm64",
           "macos-15": "macos-arm64", "macos-15-intel": "macos-x86_64"}


def sha(data):
    return hashlib.sha256(data).hexdigest()


def github(path):
    return json.loads(subprocess.check_output(["gh", "api", f"repos/{REPO}/{path}"]))


def stage(number):
    run = github(f"actions/runs/{number}")
    if (run["conclusion"] != "success" or run["path"] != ".github/workflows/portable.yml"
            or run["event"] not in ("push", "workflow_dispatch") or run["head_repository"]["full_name"] != REPO):
        raise ValueError("Expected a successful trusted native build")
    revision = run["head_sha"]
    paths = [p for p in (NATIVE / "portable").iterdir() if p.suffix in (".cpp", ".h", ".py", ".patch")]
    paths.extend((NATIVE / "fsr_bridge/src").iterdir())
    paths.extend((NATIVE / "fsr_bridge/patches").glob("*.patch"))
    shaders = NATIVE / "portable/shaders.tar.gz"
    inputs = {}
    for p in sorted(paths + [shaders, ROOT / ".github/workflows/portable.yml"]):
        name = p.relative_to(ROOT).as_posix()
        built = subprocess.check_output(["git", "show", revision + ":" + name], cwd=ROOT)
        data = p.read_bytes()
        if p != shaders:
            data = data.replace(b"\r\n", b"\n")
        if data != built:
            raise ValueError(f"{name} differs from build {number}")
        if p in paths:
            inputs[name] = sha(data)
    outputs = {}
    with tempfile.TemporaryDirectory() as tmp:
        subprocess.run(["gh", "run", "download", str(number), "-R", REPO,
                        "-p", "native-*", "-D", tmp], check=True)
        for runner, key in TARGETS.items():
            for name in ("libsalts_fsr_bridge", "libamd_fidelityfx_vk"):
                filename = name + (".so" if key.startswith("linux") else ".dylib")
                src = Path(tmp) / ("native-" + runner) / key / filename
                outputs[NATIVE / "redist" / key / filename] = src.read_bytes()
    for name in ("NOTICE.txt", "LICENSE-xplane-fsr3.txt"):
        p = NATIVE / "redist/portable" / name
        outputs[p] = p.read_bytes().replace(b"\r\n", b"\n").replace(b"\n", b"\r\n")
    for p, data in outputs.items():
        p.parent.mkdir(exist_ok=True, parents=True)
        p.write_bytes(data)
    record = dict(abi=1, revision=revision, run=run["html_url"], shaders=sha(shaders.read_bytes()),
                  sdk=json.loads((NATIVE / "build-attestation.json").read_text())["sdk"]["fidelityFX"],
                  inputs=inputs, outputs={p.relative_to(ROOT).as_posix(): sha(v) for p, v in outputs.items()})
    (NATIVE / "portable-build.json").write_text(json.dumps(record, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("run", type=int)
    stage(parser.parse_args().run)
