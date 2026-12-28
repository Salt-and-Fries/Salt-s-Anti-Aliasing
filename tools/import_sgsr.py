"""Regenerate the two SGSR shader families or compare staged output with the checkout."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
SDK = ROOT / "build/sgsr-sdk"
TEMPLATES = ROOT / "tools/sgsr"
ASSETS = Path("common/src/main/resources/assets/salts_anti_aliasing")
NOTICES = ROOT / "versions" / ASSETS / "licenses/sgsr"
MANIFEST = json.loads((NOTICES / "source-manifest.json").read_text())
KERNELS = {
    "include/sgsr/sgsr1_reference.glsl": "sgsr/v1/include/glsl/sgsr1_shader_mobile.frag",
    "include/sgsr/sgsr1_edge_reference.glsl": "sgsr/v1/include/glsl/sgsr1_shader_mobile_edge_direction.frag",
    "post/sgsr2_convert.fsh": "sgsr/v2/include/glsl_2_pass_fs/sgsr2_convert.fs",
    "post/sgsr2_upscale.fsh": "sgsr/v2/include/glsl_2_pass_fs/sgsr2_upscale.fs",
}


def sources():
    for name, digest in MANIFEST["files"].items():
        path = SDK / name
        if not path.exists():
            url = f"https://raw.githubusercontent.com/SnapdragonGameStudios/snapdragon-gsr/{MANIFEST['commit']}/{name}"
            with urllib.request.urlopen(url, timeout=30) as response:
                data = response.read()
            if hashlib.sha256(data).hexdigest() != digest:
                raise ValueError(f"Unexpected download: {name}")
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(data)
        if hashlib.sha256(path.read_bytes()).hexdigest() != digest:
            raise ValueError(f"Pinned source changed: {name}")


def replace(text, old, new, expected=1):
    if text.count(old) != expected:
        raise ValueError(f"Expected {expected} sites for {old!r}")
    return text.replace(old, new)


def generate(stage, version):
    if version in ("26.4", "26.4.1"):
        version = "26.3"  # Both releases use the same RenderPearl shader interface.
    destination = (ROOT / "versions/renderpearl/src/main/resources/assets/salts_anti_aliasing/shaders"
                   if version == "26.3" else ROOT / "versions" / version / ASSETS / "shaders")
    shared = ROOT / "versions" / ASSETS / "shaders"
    for output, source in KERNELS.items():
        (stage / output).parent.mkdir(parents=True, exist_ok=True)
        content = (SDK / source).read_text(encoding="utf-8-sig").rstrip("\n") + "\n"
        (stage / output).write_bytes(content.encode())
    # SDK digests and an exact patch keep all changes to the reference kernels reviewable.
    subprocess.run(["git", "apply", "--no-index", "--whitespace=nowarn", TEMPLATES / "interface.patch"],
                   cwd=stage, check=True)
    # textureGather returns (left upper, right upper, right lower, left lower).
    # Use precisely the centered 3x3 footprint for dilation, independent of reference depth clip.
    convert = stage / "post/sgsr2_convert.fsh"
    text = replace(convert.read_text(), "min(topLeft.x,min(min(maxC,btmLeft4),btmRight.x))",
                   "min(btmLeft4, min(min(btmRight.x, btmRight.w), min(min(topLeft.w, topLeft.z), topRight.w)))")
    convert.write_bytes(text.encode())
    for wrapper in (TEMPLATES / version).glob("*.fsh"):
        shutil.copyfile(wrapper, stage / "post" / wrapper.name)
    for kind in ("entity", "particle"):
        name = f"{kind}_motion.fsh"
        text = (shared / "post" / name).read_text()
        text = replace(text, "vec2 motion=(previousClip.xy/previousClip.w-currentClip.xy/currentClip.w)*0.5*JitterAndSize.zw;",
                       "vec2 motion=currentClip.xy/currentClip.w-previousClip.xy/previousClip.w;")
        text = replace(text, "fragColor=vec4(clamp(motion,-JitterAndSize.zw,JitterAndSize.zw),0.0,1.0);",
                       "fragColor=vec4(clamp(motion,vec2(-2.0),vec2(2.0)),1.0,1.0);")
        (stage / "post" / f"sgsr2_{name}").write_bytes(text.encode())
    if version == "26.3":
        shutil.copyfile(TEMPLATES / version / "output_srgb.glsl", stage / "include/sgsr/output_srgb.glsl")
        path = stage / "post/sgsr2_upscale.fsh"
        declaration = "layout(location = 0) out mediump vec4 Output;"
        text = replace(path.read_text(), declaration, declaration +
                       "\nlayout(location = 1) out highp vec4 DisplayColor;\n#include <salts_anti_aliasing:sgsr/output_srgb.glsl>")
        for indent in ("    ", "        "):
            line = "\n" + indent + "Output = vec4(Upsampledcw.xyz, 1.0);"
            text = replace(text, line, line + "\n" + indent + "DisplayColor = sgsrSrgbOutput(Output);")
        path.write_bytes(text.encode())
    common = {"include/sgsr/sgsr1_reference.glsl", "include/sgsr/sgsr1_edge_reference.glsl",
              "post/sgsr2_convert.fsh", "post/sgsr2_entity_motion.fsh", "post/sgsr2_particle_motion.fsh"}
    outputs = []
    for file in stage.rglob("*"):
        if file.is_file():
            relative = file.relative_to(stage)
            root = shared if relative.as_posix() in common else destination
            outputs.append((file, root / relative))
    return outputs


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--minecraft-version", choices=["26.2", "26.3", "26.4", "26.4.1"])
    parser.add_argument("--check", action="store_true", help="Compare staged outputs without modifying assets")
    args = parser.parse_args()
    sources()
    with tempfile.TemporaryDirectory() as temp:
        files = [(SDK / "LICENSE", NOTICES / "LICENSE-SGSR.txt")]
        for version in ([args.minecraft_version] if args.minecraft_version else ["26.2", "26.3"]):
            files.extend(generate(Path(temp) / version, version))
        unique = {}
        for source, output in files:
            if output in unique and unique[output].read_bytes() != source.read_bytes():
                raise ValueError(f"Conflicting output for shared SGSR asset: {output}")
            unique[output] = source
        for output, source in unique.items():
            if args.check:
                if source.read_text(encoding="utf-8").rstrip("\n") != output.read_text(encoding="utf-8").rstrip("\n"):
                    raise ValueError(f"SGSR asset differs: {output}")
            else:
                output.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(source, output)
        print(f"SGSR checked {len(files)} staged assets at {MANIFEST['commit']}")


if __name__ == "__main__":
    main()
