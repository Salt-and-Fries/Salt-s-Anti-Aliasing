# Linux and macOS

Use the jar for your Minecraft version and loader. Set the renderer to Vulkan, restart the game and check the active backend in Anti Aliasing Settings. On older Fabric versions the matching VulkanMod is required. Each jar built from this branch includes the platform libraries. The previously published 1.4 files have different contents.

| Feature | Linux x64 and ARM64 | macOS Intel and Apple Silicon |
| --- | --- | --- |
| FXAA, SMAA, TAA, MSAA, SSAA | Vulkan | Vulkan |
| NIS, FSR 1, SGSR 1 and 2 | Vulkan | Vulkan |
| FSR 2 and 3 Super Resolution | Bundled | Bundled |
| DLSS Super Resolution | Experimental, local NGX build and supported RTX device | Unavailable |
| FSR 3 Frame Generation, XeSS | Windows x64 only | Windows x64 only |

These entries describe the mod's integrations. The launcher, game, loader and GPU must also support the selected architecture and backend. For example, MSAA sample counts depend on device formats. FSR needs compute, storage image writes without a format and the required Vulkan image formats. A failed Vulkan startup or an OpenGL fallback leaves these paths unavailable. macOS requires a Vulkan implementation such as MoltenVK that works with the game. The mod uses the game's Vulkan loader, including on macOS. The portable libraries target macOS 12 or later and are built on Ubuntu 22.04 for glibc Linux.

Some Vulkan drivers offer 4× MSAA without 2×. In that case a 2× request uses 4× when both attachments support it, which can use more memory. The saved preference remains 2×. Higher requests still fall back to lower supported counts.

The Windows frame generator uses a separate replacement swapchain, presentation threads and dedicated queues. The portable libraries register only AMD's two upscalers. Intel's bundled XeSS runtime and its bridge are Windows DLLs. No compatibility layer or alternate upscaler is used to report either feature as active.

## Linux DLSS

For Linux on a supported NVIDIA RTX device, build the optional bridge locally. The Windows Streamline file picker only accepts DLLs. The Linux path uses [NVIDIA's NGX SDK](https://github.com/NVIDIA/DLSS/tree/9981c6350dc58c0ce21f024fd65e31e851c31689) and its matching release library. Review the SDK terms before use. The mod jar and published test reports do not contain NVIDIA's runtime or linked Linux bridge.

From the mod source directory, with Git, a C++20 compiler, Vulkan development headers and a JDK available, set `JAVA_HOME` to your JDK and run the following in Bash. Choose a new SDK directory.

```bash
sdk="$HOME/.local/share/salts-dlss-sdk"
arch=$(uname -m)
git clone --filter=blob:none --no-checkout https://github.com/NVIDIA/DLSS.git "$sdk"
git -C "$sdk" sparse-checkout set --no-cone /include/ "/lib/Linux_$arch/libnvsdk_ngx.a" \
    "/lib/Linux_$arch/rel/libnvidia-ngx-dlss.so.310.9.16" /LICENSE.txt
git -C "$sdk" checkout --detach 9981c6350dc58c0ce21f024fd65e31e851c31689
bash native/linux_ngx/build.sh "$sdk" "$HOME/.local/share/salts-ngx"
```

Copy the two absolute paths printed by the build into the launcher's environment as `SALTS_DLSS_BRIDGE_PATH` and `SALTS_DLSS_PLUGIN_PATH`. Alternatively pass `-Dsalts.dlss.bridgePath=/absolute/path/to/libsalts_ngx.so` and `-Dsalts.dlss.pluginPath=/absolute/path/to/rel` as JVM arguments. Keep the SDK runtime directory in place and restart Minecraft before selecting DLSS. The bridge and runtime must match the architecture of the JVM. A mixed or modified runtime is rejected.

Linux CI checks the SDK linkage, required extension query, runtime validation and rejection on non-NVIDIA devices. Rendering with NGX still requires testing on a Linux RTX machine.

## Rebuilding FSR

The [portable workflow](../.github/workflows/portable.yml) builds the libraries on both architectures of each OS. It pins [FidelityFX SDK 1.1.4](https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK/tree/c6efa6bf7f2027b3ec94f28578bb5965eabb9e55) and Vulkan headers. The [build script](../native/portable/build.py) uses the shared JNI source with POSIX patches and includes compatibility changes from [xplane-fsr3](https://github.com/JonathanOrr/xplane-fsr3/tree/fa51577c9bc2c3477e64dfdd358796aebb9ca45b). Both licenses are in the jar.

- To build on one host, set `JAVA_HOME`, install Clang with C++20 support and run `python3 native/portable/build.py /path/to/FidelityFX-SDK dist --headers /path/to/Vulkan-Headers/include`.
- To regenerate the shader inputs, first build the [patched Windows SDK](../native/fsr_bridge/README.md) in a clean build directory. Run `python native/portable/pack_shaders.py <build-directory>` to archive all 452 generated FSR Vulkan headers. Review the changed inputs and update the pinned digest in `build.py`.
- After a successful trusted native workflow, fetch the built commit and run `python tools/stage_portable.py <run-id>` with the GitHub CLI authenticated. It compares the workflow and source inputs, downloads all four pairs and updates `native/portable-build.json`. Review the hashes, rebuild the jars and run Remote validation. The Windows build attestation is separate.

Hosted rendering uses Mesa on Linux and SwiftShader on macOS. The offscreen tests check output pixels, resource lifetime and fallback behavior. They cannot measure real GPU performance or certify a specific Mac's Metal driver.

To repeat the packaged Linux test with Java 25, Mesa Vulkan, Xvfb and Xauth installed, run the following from the repository root.

```bash
export VK_DRIVER_FILES=$(find /usr/share/vulkan/icd.d -name 'lvp_icd*.json' -print -quit)
ALSOFT_DRIVERS=null xvfb-run -a bash gradlew -PciMinecraft=26.4.1 :26.4.1:fabric:runPortableClientValidation
```

This launches a separate test profile with RenderPearl's CPU device option enabled. The receipt in `run/26.4.1/portable-validation` must cover all 12 portable cases including Off. The standard `runPackagedClientValidation` task continues to require all 15 cases, including DLSS, XeSS and frame generation.

For VulkanMod on Linux x64, install Openbox as well. The [packaged client check](../.github/ci/linux-vulkanmod.sh) downloads a checksum-pinned LunarG SDK and extracts its validation layer into a temporary directory. It enables synchronization validation, including the optional shader access checks, and fails if any portable mode is skipped.

```bash
export VK_DRIVER_FILES=$(find /usr/share/vulkan/icd.d -name 'lvp_icd*.json' -print -quit)
MC=26.1.2 RUNNER_TEMP="$(mktemp -d)" bash .github/ci/linux-vulkanmod.sh
```

Check `build/validation/` for the layer log and `run/26.1.2/packaged-validation/` for the screenshots and receipt. Both packaged client jobs upload their evidence to the workflow run.
