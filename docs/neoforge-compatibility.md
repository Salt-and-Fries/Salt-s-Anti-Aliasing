# Salt's Anti Aliasing 1.4 on NeoForge

NeoForge builds use Minecraft's built-in Vulkan renderer. For earlier Minecraft versions, use [Fabric with VulkanMod](fabric-compatibility.md).

| Minecraft | NeoForge build | Java |
| --- | --- | --- |
| 26.2 | 26.2.0.93 | 25 |
| 26.3 | 26.3.0.119 | 25 |
| 26.4 | 26.4.0.34-beta | 25 |
| 26.4.1 | 26.4.1.7-beta | 25 |

## Installation

1. Install NeoForge for your Minecraft version and put the matching NeoForge jar from `build/loader-libs/` in the client's mods folder. Remove any other copies of Salt's AA from that instance.
2. Select Vulkan in Minecraft's graphics settings and restart. The NeoForge jar needs no Fabric API, Mod Menu or VulkanMod.
3. Open the configuration from Mods or Video Settings. To cycle modes, assign a key under Controls. You can reuse your Fabric configuration at `config/salts_anti_aliasing.json`.

The NeoForge and Fabric jars share the renderer, settings, shaders, diagnostics and native integrations. On 26.2 a startup hook releases the OpenGL splash window when Minecraft selects Vulkan. FSR 2 and 3 upscaling includes Linux and macOS libraries. FSR 3 frame generation and XeSS require Windows x64. See [desktop compatibility and Linux DLSS setup](desktop-platforms.md).

## Building and checking the jars

Run the Gradle wrapper with JDK 25. The release helper requires Python 3.11 or newer. A full Fabric reference build also needs the JDKs for older Fabric releases.

~~~sh
python tools/build_loaders.py
python tools/build_loaders.py --mc 26.4 --mc 26.4.1 --reuse-fabric
python tools/build_loaders.py --verify-only
~~~

The first command builds Fabric references and all four NeoForge jars. The second reuses existing Fabric builds for selected versions. The third verifies existing artifacts. The helper checks loader metadata, mixins, optional Iris hooks, assets and native hashes before copying jars to `build/loader-libs/`. Both the helper and Gradle use `built_in_vulkan_targets` in `gradle.properties` to restrict NeoForge builds.

To build or run a single version from the repository root, use the wrapper directly. On Windows use `gradlew.bat`.

~~~sh
./gradlew -p loaders -Pmc=26.4 build
./gradlew -p loaders -Pmc=26.3 -PsmokeWorld=Sweep runClient
~~~

The second command changes settings, exercises available modes and exits. Use a disposable single-player save named `Sweep` in the version's `run/neoforge/<version>/saves/` directory. The asset downloader also needs a JDK 21 toolchain. Complete first-launch accessibility setup before running an unattended sweep. Supply `-PdlssRuntimeDirectory=build/dlss-release-runtime` to test an external DLSS runtime. The release jars exclude the test code.

On WSL with Xvfb and Mesa software Vulkan, set `LIBGL_ALWAYS_SOFTWARE=1 GALLIUM_DRIVER=llvmpipe` for the test process to keep the OpenGL splash on Mesa. A mixed WSL Direct3D splash and Mesa Vulkan session can crash inside `libd3d12core.so` at exit. RenderPearl also needs `-Drenderpearl.vulkan.allowcpudevice=true` for software devices. The test logs actual rendered frames under `SALTS_SWEEP` and unsupported choices under `SALTS_UNAVAILABLE`. Verify the process exits successfully after `SALTS_SWEEP_COMPLETE`.

## Earlier in-game validation for 26.2 through 26.4

On Windows with an RTX 3060 Ti and an external DLSS runtime, NeoForge development clients ran at 1280 by 720. Each completed 15 mode checks, including Off and FSR 3 frame generation. The test opens the settings screen and checks the active mode after each switch.

| Minecraft | NeoForge and Fabric tests per loader | NeoForge in-game checks | Optional mods tested on NeoForge |
| --- | ---: | ---: | --- |
| 26.2 | 220 | 15 | Sodium |
| 26.3 | 224 | 15 | Sodium 0.9.4, Iris 1.12.3 and BSL 10.1.8 |
| 26.4 | 225 | 15 | Sodium |

On 26.3, Iris reloaded the shader pack on AA changes. Salt's AA suppressed the pack's own AA settings. Retiring the Vulkan pipeline cache with the sampler heap resolved the stale descriptor errors. A matching NeoForge Iris build was unavailable for the 26.4 test.

Vulkan validation reported live objects at shutdown (`VUID-vkDestroyDevice-device-05137`) on all three versions. Control runs without Salt's AA also reported this warning. Object counts varied, so the controls cannot establish ownership of every object. These checks cover mode transitions and rendering health on the tested hardware. They do not establish identical images or frame rates across loaders.
