"""Record a completed Windows x64 native build. Never infer inputs from public jars."""

import argparse
import hashlib
import json
import os
import re
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
NATIVE = ROOT / "native"
REDIST = NATIVE / "redist"
PIN = "c6efa6bf7f2027b3ec94f28578bb5965eabb9e55"
MANIFEST = NATIVE / "required-payload.json"


def require(condition, reason):
    if not condition:
        raise RuntimeError(reason)


def sha(path, text=False):
    data = path.read_bytes()
    if text:
        data = data.replace(b"\r\n", b"\n")
    return hashlib.sha256(data).hexdigest()


def cmake_setting(build, key):
    cache = (build / "CMakeCache.txt").read_text(encoding="utf-8")
    return re.search(rf"^{key}:\w+=(.+)$", cache, re.MULTILINE).group(1)


def compiler(build):
    records = list((build / "CMakeFiles").glob("*/CMakeCXXCompiler.cmake"))
    require(len(records) == 1, f"Use a single CMake toolchain in {build}")
    content = records[0].read_text()
    version = re.search(r'CMAKE_CXX_COMPILER_VERSION "([^"]+)"', content).group(1)
    exe = Path(re.search(r'CMAKE_CXX_COMPILER "([^"]+)"', content).group(1))
    return version, exe.with_name("dumpbin.exe")


def run_gate(build, target, name, evidence):
    # CTest does not compile its targets. Relink changes to tests and the SDK
    # backend before allowing a new source hash into the release attestation.
    subprocess.run(["cmake", "--build", str(build), "--config", "Release", "--target", target], check=True)
    result = subprocess.run(
        ["ctest", "--test-dir", str(build), "-C", "Release", "-V", "--no-tests=error", "-R", f"^{name}$"],
        capture_output=True, text=True, env={**os.environ, "SALTS_VALIDATE_PRESENT": "1"})
    require(result.returncode == 0 and evidence in result.stdout, result.stdout + result.stderr)
    return "passed"


def verify_exports(dumpbin, dll, descriptor):
    output = subprocess.check_output([str(dumpbin), "/exports", str(dll)], text=True)
    names = {line.split()[3] for line in output.splitlines() if re.match(r"^\s+\d+\s+[\dA-F]+\s+[\dA-F]+\s+\w+", line)}
    prefix = ""
    if "jni" in descriptor:
        prefix = "Java_org_betterLostItems_salts_1anti_1aliasing_client_render_vulkan_" + descriptor["jni"].replace(".", "_") + "_"
        actual = {name[len(prefix):] for name in names if name.startswith(prefix)}
        require(actual == set(descriptor["exports"]), f"JNI export inventory mismatch in {dll.name}")
        for entry in descriptor.get("layerExports", []):
            require(entry in names, f"Missing layer export {entry} in {dll.name}")
    for entry in descriptor["exports"]:
        require(prefix + entry in names, f"Missing {entry} export in {dll.name}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("sdk-build", "fsr", "dlss", "xess"):
        parser.add_argument("--" + key, required=True, type=Path)
    args = parser.parse_args()
    sdk = Path(cmake_setting(args.fsr, "SALTS_FFX_SDK"))
    require((sdk / "ffx-api").samefile(cmake_setting(args.sdk_build, "CMAKE_HOME_DIRECTORY")), "Different SDK checkouts")
    proxy = args.sdk_build / "proxy-tests"
    require((NATIVE / "fsr_bridge/tests").samefile(cmake_setting(proxy, "CMAKE_HOME_DIRECTORY")),
            "Wrong proxy test source")
    require(sdk.samefile(cmake_setting(proxy, "SALTS_FFX_SDK")), "Proxy tests link a different FidelityFX SDK")
    for key in ("Vulkan_INCLUDE_DIR", "Vulkan_LIBRARY"):
        require(Path(cmake_setting(args.sdk_build, key)).samefile(cmake_setting(proxy, key)),
                f"Proxy and runtime use different {key}")
    revision = subprocess.check_output(["git", "-C", str(sdk), "rev-parse", "HEAD"], text=True).strip()
    require(revision == PIN, f"Unexpected FidelityFX revision {revision}")
    patch = NATIVE / "fsr_bridge/patches/fidelityfx-1.1.4-vulkan-correctness.patch"
    diff = subprocess.check_output(["git", "-C", str(sdk), "diff", "--no-color", "--no-ext-diff", "--abbrev=7", "HEAD"])
    require(diff.replace(b"\r\n", b"\n") == patch.read_bytes().replace(b"\r\n", b"\n"), "SDK differs from the checked-in patch")
    version, dumpbin = compiler(args.fsr)
    require(compiler(proxy)[0] == compiler(args.sdk_build)[0] == version, "Different proxy or runtime compiler")
    external = {}
    products = {}
    inputs = [MANIFEST]
    for name, build in (("fsr", args.fsr), ("dlss", args.dlss), ("xess", args.xess)):
        source = NATIVE / f"{name}_bridge"
        require(source.samefile(cmake_setting(build, "CMAKE_HOME_DIRECTORY")), "Wrong CMake source")
        require(compiler(build)[0] == version, "Different C++ toolchains")
        dll = build / "Release" / f"salts_{name}_bridge.dll"
        products[dll.name] = dll
        for path in sorted(source.rglob("*")):
            if not path.is_file() or (path.name != "CMakeLists.txt" and path.suffix not in {".h", ".hpp", ".cpp", ".patch", ".ps1"}):
                continue
            inputs.append(path)
            if path.suffix in (".cpp", ".h", ".hpp") and "tests" not in path.parts:
                require(path.stat().st_mtime_ns <= dll.stat().st_mtime_ns, f"Rebuild {dll.name} after changing {path.name}")
        vulkan = Path(cmake_setting(build, "SALTS_VULKAN_HEADERS"))
        external[name + "VulkanCoreHeader"] = sha(vulkan / "include/vulkan/vulkan_core.h")
    require(cmake_setting(args.dlss, "SALTS_DLSS_WITH_STREAMLINE") == "ON", "DLSS stub build")
    require(cmake_setting(args.fsr, "SALTS_FSR_WITH_FFX_SDK") == "ON", "FSR stub build")
    streamline = Path(cmake_setting(args.dlss, "SALTS_STREAMLINE_SDK"))
    external["streamlineHeader"] = sha(streamline / "include/sl_version.h")
    external["streamlineImportLibrary"] = sha(streamline / "lib/x64/sl.interposer.lib")
    external["vulkanImportLibrary"] = sha(Path(cmake_setting(args.sdk_build, "Vulkan_LIBRARY")))
    external["jniHeader"] = sha(Path(cmake_setting(args.fsr, "JAVA_INCLUDE_PATH")) / "jni.h")
    products["amd_fidelityfx_vk.dll"] = sdk / "ffx-api/bin/amd_fidelityfx_vk.dll"
    for line in diff.decode("utf-8").splitlines():
        if line.startswith("+++ b/"):
            path = sdk / line[6:]
            require(path.stat().st_mtime_ns <= products["amd_fidelityfx_vk.dll"].stat().st_mtime_ns,
                    f"Rebuild FidelityFX after changing {path.name}")
    spec = json.loads(MANIFEST.read_text())
    outputs = {}
    for relative in sorted([*spec["libraries"], *spec["resources"]]):
        path = REDIST / relative
        digest = sha(path)
        if relative in spec["libraries"]:
            verify_exports(dumpbin, path, spec["libraries"][relative])
            if path.name == "libxess.dll":
                require(digest == "251659dd84a3e84de67c886a4186e01f3eca49b00641906fe38bb6b807e5d5b7", "Wrong Intel DLL")
            else:
                require(sha(products[path.name]) == digest, f"Stale staged binary {relative}")
        outputs[path.relative_to(ROOT).as_posix()] = digest
    result = {
        "schema": 1,
        "toolchain": {"generator": cmake_setting(args.fsr, "CMAKE_GENERATOR"), "msvc": version, "configuration": "Release x64",
                      "cmake": subprocess.check_output(["cmake", "--version"], text=True).splitlines()[0]},
        "sdk": {"fidelityFX": PIN, "streamline": "2.14.1", "xess": "de0fb9c1c510661c571164e1418ceca8101dab69"},
        "externalSha256": external,
        "inputs": {p.relative_to(ROOT).as_posix(): sha(p, text=True) for p in sorted(inputs)},
        "outputs": outputs,
        "tests": {
            "presentFaults": run_gate(proxy, "fsr_present_faults", "proxy_acquire_and_present_faults",
                                      "Two independent clients: 61/61 passed, synchronization validation on"),
            "bridgeFaults": run_gate(args.fsr, "fsr_bridge_faults", "bridge_failure_recovery", "delayed retirement"),
            "dlssClear": run_gate(args.dlss, "salts_dlss_clear_test", "dlss_clear_compatibility", "thread isolation"),
        },
    }
    (NATIVE / "build-attestation.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print("Verified staged native outputs, SDK patch, exports and all three native test gates.")


if __name__ == "__main__":
    main()
