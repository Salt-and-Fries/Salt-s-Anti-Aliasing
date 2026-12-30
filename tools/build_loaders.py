"""Build and audit NeoForge jars for Minecraft's built-in Vulkan renderer."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tomllib
import zipfile

ROOT = Path(__file__).resolve().parents[1]
LOADERS = ROOT / "loaders"
PACKAGE = "org/betterLostItems/salts_anti_aliasing/"
ASSETS = "assets/salts_anti_aliasing/"
NATIVE = ASSETS + "native/"


def properties(path):
    return dict(line.strip().split("=", 1) for line in path.read_text().splitlines()
                if "=" in line and not line.startswith("#"))


def require(condition, message):
    if not condition:
        raise ValueError(message)


def adapter_for(mc, pins):
    return pins.get("adapter_" + mc.replace(".", "_"), mc)


def targets(pins):
    versions = pins["built_in_vulkan_targets"].split(",")
    adapters = {p.name for p in LOADERS.iterdir() if p.name[0].isdigit() and (p / "java").is_dir()}
    require(len(versions) == len(set(versions)) and
            {adapter_for(mc, pins) for mc in versions} == adapters and adapters <= set(versions),
            "NeoForge adapters must match the built-in Vulkan targets")
    for mc in versions:
        require(pins.get("neoforge_version_" + mc.replace(".", "_")), f"Missing NeoForge version for {mc}")
    return versions


def build(mc, offline):
    java = str(Path(os.environ["JAVA_HOME"]) / "bin/java") if "JAVA_HOME" in os.environ else "java"
    cmd = [java, "-classpath", "gradle/wrapper/gradle-wrapper.jar",
           "org.gradle.wrapper.GradleWrapperMain", "--console=plain", "--max-workers=2"]
    if offline:
        cmd.append("--offline")
    if mc:
        cmd.extend(["-p", "loaders", "--project-cache-dir", f"loaders/.gradle/{mc}", f"-Pmc={mc}"])
    subprocess.run(cmd + [":build"], cwd=ROOT, check=True)


def verify(mc, version, adapter):
    name = f"salts-anti-aliasing-neoforge-mc{mc}-{version}.jar"
    path = LOADERS / "build" / mc / "libs" / name
    fabric = ROOT / "build/libs" / f"salts-anti-aliasing-mc{mc}-{version}.jar"
    with zipfile.ZipFile(path) as jar, zipfile.ZipFile(fabric) as reference:
        files = set(jar.namelist())
        require(len(files) == len(jar.namelist()) and jar.testzip() is None, "Duplicate or corrupt entries")
        spec = tomllib.loads(jar.read("META-INF/neoforge.mods.toml").decode())
        mod, = spec["mods"]
        require(mod["modId"] == "salts_anti_aliasing" and mod["version"] == version, "Wrong mod version")
        require(any(dep["modId"] == "minecraft" and dep["versionRange"] == f"[{mc}]"
                    for dep in spec["dependencies"][mod["modId"]]), "Wrong Minecraft dependency")
        require(files.isdisjoint({"fabric.mod.json", "META-INF/mods.toml"}) and not any(
            re.search(r"(^control/|/smoke/|/SweepMixin\.|/SmokeWorld\.|/gametest/|/modmenu/)", x)
            for x in files), "Development or other loader files leaked into jar")
        for entry in files:
            if entry.endswith(".class") and entry.startswith(PACKAGE):
                data = jar.read(entry)
                require(not any(pkg in data for pkg in (b"net/fabricmc/", b"net/minecraftforge/", b"net/vulkanmod/")),
                        f"Unexpected loader dependency in {entry}")
        require(PACKAGE + "client/SaltsAntiAliasingClient.class" in files, "Missing loader entrypoint")
        require(not any(x.endswith(".jar") or x.startswith(PACKAGE + "vulkanmod/") for x in files),
                "Unexpected bundled library or VulkanMod backend")
        registrations = {record["config"] for record in spec["mixins"]}
        hook = "window" if mc == "26.2" else "iris"
        expected = {"salts_anti_aliasing.client.mixins.json", f"salts_anti_aliasing.{hook}.mixins.json"}
        require(registrations == expected == {x for x in files if x.endswith(".mixins.json")},
                "Mixin registrations differ")
        for filename in registrations:
            mixins = json.loads(jar.read(filename))
            if "plugin" in mixins:
                require(mixins["plugin"].replace(".", "/") + ".class" in files, "Missing mixin plugin")
            for key in ["client", "mixins"]:
                for cls in mixins.get(key, []):
                    require((mixins["package"] + "." + cls).replace(".", "/") + ".class" in files,
                            f"Missing {cls}")
        if hook == "iris":
            plugin = PACKAGE + "client/compat/iris/IrisMixinPlugin.class"
            source = ROOT / "versions" / adapter / "fabric/src/client/java" / (plugin[:-6] + ".java")
            names = re.findall(r'"([A-Za-z0-9]+Mixin)"', source.read_text(encoding="utf-8"))
            # The configs use the optional Iris plugin to supply the mixins at runtime.
            iris = PACKAGE + "mixin/client/iris/"
            require(names and plugin in files, "Missing Iris integration")
            for cls in names:
                require(iris + cls + ".class" in files, f"Missing Iris hook {cls}")

        def assets(archive):
            return {x for x in archive.namelist() if x.startswith(ASSETS) and not x.endswith("/")}

        shared = assets(reference)
        require(assets(jar) == shared, f"Different assets {assets(jar) ^ shared}")
        for filename in shared:
            if not filename.startswith(NATIVE):
                require(jar.read(filename) == reference.read(filename), f"Different resource {filename}")
        native = json.loads((ROOT / "native/build-attestation.json").read_bytes())["outputs"]
        native.update(json.loads((ROOT / "native/portable-build.json").read_bytes())["outputs"])
        expected_native = {NATIVE + path.removeprefix("native/redist/") for path in native}
        require({name for name in assets(jar) if name.startswith(NATIVE)} == expected_native,
                "Unexpected or incomplete native payload")
        for source, digest in native.items():
            file = NATIVE + source.removeprefix("native/redist/")
            require(hashlib.sha256(jar.read(file)).hexdigest() == digest, f"Bad native hash {file}")
        for entry in files:
            if entry.lower().endswith((".dll", ".so", ".dylib")) and not entry.startswith(NATIVE):
                raise ValueError(f"Unexpected native {entry}")
    return path


def main():
    pins = properties(ROOT / "gradle.properties")
    matrix = targets(pins)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mc", choices=matrix, action="append", help="Repeat for selected versions")
    parser.add_argument("--offline", action="store_true")
    parser.add_argument("--verify-only", action="store_true", help="Audit and collect existing builds")
    parser.add_argument("--reuse-fabric", action="store_true", help="Reuse previously built Fabric reference jars")
    args = parser.parse_args()
    version = pins["mod_version"]
    if not (args.verify_only or args.reuse_fabric):
        build(None, args.offline)
    output = ROOT / "build/loader-libs"
    output.mkdir(exist_ok=True, parents=True)
    for mc in args.mc or matrix:
        if not args.verify_only:
            build(mc, args.offline)
        artifact = verify(mc, version, adapter_for(mc, pins))
        shutil.copy2(artifact, output)
        print("Verified", artifact.name, flush=True)


if __name__ == "__main__":
    main()
