# Salt's Anti Aliasing

Find setup instructions and compare anti-aliasing methods in the [Salt's Anti-Aliasing Wiki](https://saltandfries.com/wiki/minecraft-mods/salts-anti-aliasing/).

Salt's Anti Aliasing is a client-side Minecraft mod for Fabric and NeoForge with anti-aliasing, sharpening, spatial and temporal upscaling, and FSR 3 frame generation.

**Version 1.4.1** adds [FSR 2 and FSR 3 upscaling on Linux and macOS](docs/desktop-platforms.md) and fixes VulkanMod window resizing. Install one jar for your exact Minecraft version and loader.

**[NeoForge](docs/neoforge-compatibility.md)** supports Minecraft **26.2, 26.3, 26.4 and 26.4.1** with Java 25. Select Minecraft's built-in Vulkan renderer and restart. For older supported versions, use Fabric with VulkanMod.

**Fabric** users on 26.4 and 26.4.1 should use the matching Fabric jar with Java 25, Fabric Loader 0.20.1 or newer and Fabric API for their exact release. Select Vulkan and restart Minecraft. See the [changelog](CHANGELOG.md#14) and [26.4 validation results](docs/fabric-26.4-implementation-validation.md).

The **main** branch uses Prism to build Fabric jars for Minecraft releases supported by VulkanMod and for the built-in Vulkan renderer. The [changelog](CHANGELOG.md#141) covers the changes in 1.4.1. The [earlier validation results](docs/vulkanmod-port-progress.md) and [1.1 artifact report](docs/fabric-validation-report.json) describe historical builds.

```text
VulkanMod targets: 1.18.2; 1.19.2–1.19.4; 1.20–1.20.6;
                  1.21–1.21.5; 1.21.9–1.21.11; 26.1–26.1.2
Built-in Vulkan targets: 26.2, 26.3, 26.4 and 26.4.1
Fabric Loader >= 0.20.1 for 26.4 and 26.4.1, >= 0.19.5 for earlier builds
Fabric API matching each Minecraft version
Java 17 for 1.18.2–1.20.4; Java 21 for 1.20.5–1.21.11; Java 25 for 26.x
```

## Run tests on GitHub

Open [Actions → Remote validation](https://github.com/Salt-and-Fries/Salt-s-Anti-Aliasing/actions/workflows/remote.yml), choose **Run workflow**, select the branch and run it. Pull requests and pushes to `main` also trigger this workflow.

- **Fabric + NeoForge** runs JUnit on each loader, compiles Fabric client tests, checks jar metadata, mixins and native payloads, and compares shaders and assets across loaders.
- **Hosted CI / Verify** runs the shared VulkanMod backend tests with Mesa software Vulkan and checks the 23 older Fabric jars.
- **Windows shader compiler and JNI** runs the Windows-only executor test and exercises the bundled FSR bridge on x64.
- **Desktop tests** runs the VulkanMod renderer and modern NeoForge tests on Linux ARM64 and both Intel and Apple Silicon Macs. Linux x64 runs the modern tests on both loaders across the full version matrix.
- **Portable FSR builds** rebuilds the Linux and macOS libraries when the [native implementation](docs/desktop-platforms.md) changes.
- The job summaries show the tested revision and counts. Download the paired jars from the run's **Artifacts** section, for example `jars-mc26.4.1`. Reports and jars expire after five days.

The Linux and Mac jobs render offscreen frames with the packaged FSR 2 and 3 libraries and check pixel values, quality presets, resizing, mode switching and shutdown. Linux uses Mesa with synchronization validation for FSR. Macs use SwiftShader.

Linux x64 jobs launch the packaged Fabric jars for 26.4.1 with Minecraft's built-in Vulkan renderer and 26.1.2 with VulkanMod. Both check all 11 portable modes and Off in a world and save screenshots and a jar-specific receipt. The VulkanMod job also checks synchronization during preset changes, resize, resource reload and shutdown. The full hardware validation task still requires all 15 modes.

The manual **Focused client** and **Focused compatibility** workflows run the same 12 portable cases in the 26.3 Fabric development client, respectively without and with the pinned stable Sodium build. They explicitly select `-PportableGameTest` for hosted Linux. Running `:26.3:fabric:runClientGameTest` without that flag still exercises the full hardware suite.

## Project Layout

```text
loaders/                    NeoForge entry point and built-in Vulkan version adapters
tools/build_loaders.py      Cross-loader release build and package verification
versions/
  fabric-platform/          Fabric implementation of shared loader services
  fabric-shared/            Settings, diagnostics and native support for both loaders
  common/src/main/          Portable config, render API/planning, and shared assets
  vulkanmod/
    src/main/              Shared VulkanMod GPU backend and rendering algorithms
    fabric/src/main/       Fabric rendering and input for VulkanMod
    adapters/              Typed Minecraft/VulkanMod renderer and UI families
    compatibility/         Official dependency pins, hashes, and release matrix
  <older version>/fabric/  Per-version metadata, mixin registration, and public jar
  26.2/                    Built-in Vulkan / Blaze3D / GLFW adapters and shaders
  modern/                  Shared built-in Vulkan logic, UI and validation
  renderpearl/src/         Shared 26.3 through 26.4.1 shaders, runtime, mixins and tests
  26.3/ and 26.4/          Per-release Fabric metadata and renderer adapters
  26.4.1/                  Patch metadata, reuses the 26.4 renderer and tests
```

The Fabric version matrix lives in `settings.gradle.kts`. Both loaders use `built_in_vulkan_targets` in `gradle.properties` for the built-in renderer. The root `build.gradle.kts` configures Prism metadata and dependencies. Fabric builds use `gradle/fabric.gradle` for built-in Vulkan and `gradle/fabric-vulkanmod.gradle` for older targets. NeoForge builds use `loaders/build.gradle`. Minecraft 26.2, 26.3, 26.4 and 26.4.1 require no VulkanMod. Earlier Fabric jars require the exact VulkanMod release pinned in their metadata and [compatibility matrix](versions/vulkanmod/compatibility/build-targets.json). VulkanMod does not advertise 1.21.6–1.21.8. See [project structure and build commands](docs/project-structure.md) and [26.2 implementation and validation](docs/fabric-26.2-implementation-validation.md).

The [Fabric installation table](docs/fabric-compatibility.md) lists the matching native mod, Fabric API, and Java version for each release.

## Architecture Goal

The code is organized around two ideas:

1. **Core logic should be portable.**
   Config values, mode semantics, quality presets, pipeline planning, pass ids, target descriptions, metrics shape, and debug concepts should not care which Minecraft minor version is running.

2. **Platform glue should be replaceable.**
   Mixins, Fabric APIs, Minecraft render target classes, keyboard descriptors, post-chain APIs, and Vulkan/GPU details belong in adapter layers that can differ between jars.

## Current Package Boundaries

```text
org.betterLostItems.salts_anti_aliasing
  client/
    config/              Shared config and mode data.
    gui/                 Fabric/Minecraft UI adapters.
    metrics/             Runtime metrics and report generation.
    debug/               Debug HUD and edge analysis helpers.
    platform/modern/     Built-in Vulkan bridge facade.
    render/
      api/               Backend-neutral render vocabulary.
      common/            Shared planning/runtime coordination.
      vulkan/            Vulkan renderer controllers and capability policy.
  mixin/client/          Version-specific Minecraft hook points.
```

## Important Separation Rules

- Core config enums must not create Minecraft `Component` objects.
- Core pipeline planning must not know about mixin descriptors.
- Mixins should delegate immediately to `client.platform.modern`.
- `client.platform.modern` may know about Minecraft classes and renderer hook descriptors.
- `client.render.vulkan` may know about Minecraft's Vulkan/GPU resources and renderer internals.
- Version checks should not be added here to support unrelated jar families.
- Future targets belong in their own version/loader directories with their own renderer adapters.

## Rendering Modes

The branch is structured around these modes:

```text
Off
FXAA
MSAA
SSAA
SMAA
NIS Upscale
DLSS Super Resolution
Intel XeSS Super Resolution
SGSR 1 Upscale
SGSR 2 Super Resolution
FSR2 Super Resolution
FSR3 Super Resolution
FSR3 Super Resolution + Frame Generation
FSR1 Upscale
TAA
```

Sharpening is an independent 0–100% control available with every mode, including Off, and defaults to 0%. Each world frame resolves the saved request against the current Vulkan capabilities. Diagnostics show the delivered mode and any fallback. Older jars use their pinned VulkanMod backend. Minecraft 26.2, 26.3, 26.4 and 26.4.1 use the built-in Vulkan backend. Non-Vulkan modern sessions keep saved settings but block rendering and mode cycling until Minecraft is restarted on Vulkan.

SGSR 1 and SGSR 2 use Qualcomm's BSD-licensed portable shaders and need no separate vendor runtime. SGSR 1 is spatial, with optional pre-AA and directional edges; SGSR 2 uses the official two-pass fragment temporal path. Both offer independent Native, Quality, Balanced and Performance settings. They run on RTX 3060 Ti; Snapdragon/Adreno qualification is pending external testing. See [SGSR setup](docs/sgsr-setup.md), [tester instructions](docs/sgsr-testing.md) and [validation results](docs/sgsr-validation.md).

MSAA also exposes an optional alpha-to-coverage control, disabled by default. Enabling it smooths cutout texture edges but may make distant foliage fade or stipple.

SSAA percentages are per axis. The 200% option renders at twice the output width and twice the output height, so it evaluates four source pixels for every output pixel: conventional 4x SSAA. The selectable range now extends to 800% per axis (64x as many scene pixels). Values above 400% display an extreme-performance warning because they may heavily impact frame rate and GPU memory usage or exceed the GPU's maximum texture size at high output resolutions.

The optional **Cycle AA Mode** key binding is unbound by default so it cannot collide with shader-pack shortcuts (including Iris's `O` binding). It can be assigned under Minecraft's Controls screen; existing custom bindings remain intact. Existing installations that already saved the old `O` default should clear or reassign it once in Controls.

## Sodium and Iris on Fabric 26.3 through 26.4.1

For Minecraft 26.4.1, use **Sodium 0.9.4+mc26.4** and optionally **Iris 1.12.5+mc26.4.1**.
For Minecraft 26.4, use **Sodium 0.9.4+mc26.4** and optionally **Iris 1.12.4+mc26.4**.
The 26.3 adapter supports **Sodium 0.9.2+mc26.3**, **0.9.3-beta.1+mc26.3**, and
**0.9.3+mc26.3** on Minecraft's **Vulkan** backend. Sodium's terrain batching, compressed vertices and
chunk workers remain in charge of terrain. The mod applies AA at the shared world
render boundary, preserves Sodium's classic/OIT pipeline layouts and formats,
and recognizes Sodium terrain fragment sources when applying optional MIP bias.
Entity motion capture preserves Sodium's bulk vertex-writing API; unfamiliar
position encodings keep rendering but omit that mesh from temporal object matching.
The capture budget also limits bulk position reads and rejects partial mesh histories.

Default `runClient` remains a no-Sodium control. For isolated development profiles:

```powershell
.\gradlew.bat runClient -PsodiumProfile=stable
.\gradlew.bat :26.3:fabric:runClient -PsodiumProfile=beta
```

These opt-in profiles use the full pinned Sodium runtime, verify its SHA-256 before
launch, select Vulkan, and keep their settings/worlds under
`run/26.4/sodium-stable` or `run/26.3/sodium-beta`. They do not package Sodium in
the release jar. Normal native feature requirements still apply: DLSS needs a
supported RTX GPU and user-supplied runtime, and FSR3 frame generation needs the
required Vulkan features and separate queues. An unavailable FG capability falls
back to FSR3 upscaling through the existing mode-capability policy.

With a supported Iris version, an active Salt's AA mode turns off recognized
shader-pack AA controls and grays them out in Iris. Turning Salt's AA off restores the
pack's saved settings. The integration recognizes common boolean AA switches, selectors
with explicit Off values, and the AA controls used by Complementary and MakeUp Ultra Fast.
Packs with AA built into their shaders need to expose a recognized Off setting for this
to work. With a supported Iris shader pack, MSAA resolves multisampled world attachments
before the shader pack composites them. Iris and the GPU determine the highest available
sample count. Other Sodium versions and GPU/driver combinations need their own qualification.

Qualification on RTX 3060 Ti / NVIDIA 591.86 includes 55 stable-Sodium capture
groups, 24 beta groups and a nine-case no-Sodium control, with actual generated
frame readbacks. MIP changes were checked on a minified checker texture, not only
by the slider label. These are short, controlled tests rather than all-hardware
certification or performance benchmarks.

The extended M/L model tests exposed internal image-clear synchronization hazards
in both tested NVIDIA runtime sets: DLSS 310.9.1 / Streamline 2.14.1 and
DLSS 310.9.16 / Streamline 2.14.16. The mod's bridge now registers a private,
process-local Vulkan layer that adds the missing transfer destination stage/access
to initial shader-use image transitions recorded inside DLSS evaluation. Clears
are forwarded directly, including K/Auto's steady-state histogram clears; ordinary
game/FSR barriers are unchanged. NVIDIA DLLs, model choices and
temporal inputs are unchanged. The repair is visible to synchronization validation;
it does not filter warning messages. Existing 2.14.1 installations receive it
when updating the mod, without downloading another NVIDIA runtime.

Native crash dumps traced the intermittent Windows/Java 25 startup/reload fault
through Shaderc's Java include callback during asynchronous shader compilation.
Windows/Java 25 pipeline-compilation jobs now use a separate bounded daemon pool
with 4 MiB thread stacks and normal priority. The original asynchronous operation,
compiler inputs and include resolver are preserved. OpenGL's deferred GPU finalization
retains its original scheduling. Idle
compiler threads expire after 30 seconds; regular frame rendering uses no extra
task or wait. This applies in public jars and `runClient`, including Sodium,
without launcher arguments or a global LWJGL callback-policy change.

The earlier shared-arena experiment reproduced the original crash once full dumps
were collected; it is not enabled by the mod or development profiles. The new
compiler-pool change is a targeted compatibility measure for the observed path,
not a general JVM repair. A smaller-stack dedicated-pool control also survived,
so stack size has not been isolated as the sole contributing factor.

The follow-up also corrects a Vulkan 1.2 descriptor-indexing declaration in
FSR-only sessions. Promoted individual features remain enabled in the core struct;
the redundant EXT declaration is removed so it does not require an unrelated
umbrella feature bit. See `output/runtime-stability-fixes-2026-10-25/` for the
follow-up validation evidence and remaining limits.

## Anti Aliasing Settings

Open **Options → Video Settings → Anti Aliasing Settings**. All mod controls now live in this
dedicated menu. Mod Menu and the Sodium integration open the same screen.

The selected method determines which controls appear. **Advanced controls** exposes additional
parameters, diagnostic views and optional native-runtime overrides. Sliders preview immediately;
leaving the screen saves them. Reset this method restores its image-quality defaults, while Reset
all restores the mod's controls without erasing explicit native-runtime paths.

| Method | Available image-quality controls |
| --- | --- |
| FXAA | Subpixel blend, edge threshold, minimum contrast |
| MSAA | Sample count and optional cutout alpha-to-coverage |
| SSAA | Per-axis resolution scale, area/tent resolve, linear-light/encoded averaging |
| SMAA | Low/Medium/High/Ultra search quality and edge threshold |
| FSR1 / NIS / SGSR 1 | Input resolution, anti-aliasing before upscaling, optional terrain MIP bias |
| TAA | History contribution, luminance/depth rejection, variance clipping, jitter length, history filter, geometry motion and confidence views |
| DLSS | SDK quality preset, geometry motion, particle alpha threshold, terrain MIP bias and buffer diagnostics |
| FSR2 / FSR3 | SDK quality preset, geometry motion, reactive/composition-mask controls, terrain MIP bias and buffer diagnostics |
| FSR3 + FG | FSR3 controls, frame-generation toggle and rendered/display-present counters |

With FSR1, NIS or SGSR 1, **Anti aliasing before upscale** offers Off, FXAA, SMAA
(default), TAA, MSAA and SSAA. TAA accumulates frames at the input resolution.
World MSAA requests 2×, 4× or 8×, depending on GPU support. World SSAA renders at
125–200% of the input size on each axis, then reduces it to the selected input size.
At 200% this costs four times as many scene pixels and can exceed native resolution.
Hand AA has its own setting. The HUD stays at native resolution.

To sharpen after SMAA or FXAA, open **Advanced controls**, set **Sharpening filter** to
**NVIDIA NIS** and raise **Sharpness** above 0%. The bundled NVSharpen shader, adapted from
NVIDIA Image Scaling SDK 1.0.3, works at the output resolution, including with AA set to Off.
It sets its own limits based on brightness and contrast. The overshoot slider applies to
**Edge-adaptive (custom)**, the default filter, and **Custom Unsharp**.
FSR2 and FSR3 use native sharpening when their evaluation succeeds.

Sharpness defaults to 0%, which skips the sharpening pass. Terrain MIP bias defaults to Off
because aggressive detail sampling can increase shimmer. Configuration v3 preserves explicit
v2 sharpening amounts and maps legacy NIS Sharpen modes to the independent NVIDIA NIS filter.

Diagnostics show the effective renderer, internal resolution, fallback reason and estimated payload
of directly owned scene targets. The estimate excludes SDK allocations, temporary post-chain targets
and driver overhead. **Retry rendering** clears recoverable controller failures on the render thread.

## Metrics And Diagnostics

When `recordMetrics` is enabled, the mod writes `salts_anti_aliasing_metrics_latest.json` to Minecraft's `logs` directory and archives a timestamped copy when the recording session ends. In addition to frame-time and FPS statistics, report version 2 includes a bounded structured diagnostics timeline with:

- complete JVM, operating-system, Fabric mod-list, GPU, driver, Vulkan-device, queue-family, and extension context;
- requested settings, completed world-frame outcome, render targets, capability decisions and automatic fallbacks
- MSAA image-format/sample support and allocation attempts;
- render-target creation, resize, replacement, and destruction events;
- TAA, DLSS, FSR2, FSR3, and frame-generation initialization, temporal reset, evaluation, swapchain, present, and recovery state;
- warnings and failures with native result codes and full Java exception stack traces;
- lag-spike, severe-lag-spike, FPS-drop, heap, processor, and thread information.

The newest 4,096 diagnostic events are retained so a recurring failure cannot grow the report without limit. The report includes total counts by severity/category and a dropped-event count when that limit is exceeded. Recording remains a no-op while `recordMetrics` is disabled.

Frame intervals are attributed to the completed mode. Aggregate counters span the session.
FPS percentiles use the most recent 8,192 samples per series. For a longer finite
benchmark, set `-Dsalts.metrics.sampleWindow=120000` before startup. The upper
bound is 1,000,000 samples per series. Increasing it uses more heap and adds work to
the report writer. Frame-generation counters describe accepted presentations.
They do not measure monitor scanout.

If the settings file is malformed, inaccessible or from a newer version, edits are
session-only. Back up and repair the file before restarting. The mod preserves the
existing file and logs the reason. Reset All preserves native runtime paths.

## DLSS Super Resolution

DLSS requires supported RTX hardware, Vulkan and a user-supplied NVIDIA runtime. Linux users can try [the experimental NGX integration](docs/desktop-platforms.md#linux-dlss). The following setup uses Streamline on Windows x64.
The public jar includes the mod's JNI bridge; NVIDIA's runtime DLLs are excluded from every build.
Open **Video Settings → Anti Aliasing Settings**, select **DLSS Super Resolution**, then use
**Set up DLSS** below Advanced controls. Download Streamline **2.14.16**,
extract it, then connect `bin/x64/nvngx_dlss.dll` using the system file picker. The mod checks the
five matching production DLLs and copies them into this Minecraft instance. Complete
production sets from **2.14.1** remain supported; mixed releases are rejected. Restart Minecraft
completely, then select DLSS Super Resolution. See [the setup guide](docs/dlss-setup.md).

This same flow works with `./gradlew runClient`. Its settings live in `run/26.4`, separately from
your launcher installation. Developers can instead use a local runtime for one launch:

```powershell
.\gradlew.bat runClient -PdlssRuntimeDirectory="C:/SDKs/Streamline/bin/x64"
```

The property only sets the development JVM's runtime path; it never packages NVIDIA DLLs.
DLSS Auto selects Quality through 1080p, Balanced through 1440p, and Performance above 1440p.
Advanced explicit overrides remain available:

```text
dlssBridgePath       optional custom bridge path (blank uses the included bridge)
dlssPluginPath       absolute path to the Streamline plugin/DLSS runtime folder
dlssApplicationId    optional NVIDIA-provided application ID (0 uses the mod's project ID)
dlssLogPath          optional absolute log output folder
```

The same values can be overridden before startup with:

```text
SALTS_DLSS_BRIDGE_PATH
SALTS_DLSS_PLUGIN_PATH
SALTS_DLSS_APPLICATION_ID
SALTS_DLSS_LOG_PATH
```

or Java properties:

```text
salts.dlss.bridgePath
salts.dlss.pluginPath
salts.dlss.applicationId
salts.dlss.logPath
```

The native bridge project lives in `native/dlss_bridge`. The normal Gradle build packages the prebuilt bridge from `native/redist/dlss/windows-x86_64`; rebuilding it requires a local NVIDIA Streamline SDK.

The shared renderer requires DLSS bridge ABI 6. Rebuild older custom bridges. Configure the runtime before starting Minecraft so the game can enable the required Vulkan extensions and features at device creation. Changing runtime paths during a session requires a restart.

## AMD FSR2/FSR3

This branch packages FSR 2 and 3 Super Resolution for Windows x64, Linux x64 and ARM64, and macOS Intel and Apple Silicon in the same jar. Install the jar, select a supported Vulkan renderer, restart Minecraft and choose an FSR mode. Check [desktop compatibility](docs/desktop-platforms.md) for device requirements and test coverage. FSR 3 Frame Generation still needs the Windows x64 presenter.

Advanced overrides are still available:

```text
SALTS_FSR_BRIDGE_PATH
SALTS_FSR_RUNTIME_PATH
SALTS_FSR_LOG_PATH
```

or Java properties:

```text
salts.fsr.bridgePath
salts.fsr.runtimePath
salts.fsr.logPath
```

If neither bridge nor runtime path is configured, the bundled native files are extracted to `.minecraft/salts_anti_aliasing/native/...` and loaded from there. FSR3 Frame Generation remains separate from FSR3 Super Resolution and only appears when the real FidelityFX Vulkan frame-generation swapchain path initializes successfully. The integration reserves distinct SDK queues during Vulkan device creation, keeps HUD-less scene capture immediately before GUI rendering, and verifies actual generated display presents through FidelityFX rather than estimating them from Minecraft's frame rate.

## Platform Hook Layer

`ModernMinecraftHooks` is the main facade between mixins and the renderer.

Mixins should do only this:

1. Land on a Minecraft method.
2. Collect parameters.
3. Delegate to `ModernMinecraftHooks`.

This keeps version-porting work contained. Other jar branches can provide a facade with the same intent but different descriptors and renderer calls.

## Build

```powershell
.\gradlew.bat build
```

Run Gradle with Java 25 or newer. The root build verifies and collects all 27
main Fabric jars as `build/libs/salts-anti-aliasing-mc<version>-1.4.1.jar`.
Each target also produces its jar under `versions/<version>/fabric/build/libs/`.

After building Fabric, run `python tools/build_loaders.py --reuse-fabric` to build
and verify NeoForge 26.2, 26.3, 26.4 and 26.4.1. The [NeoForge jars](docs/neoforge-compatibility.md)
go in `build/loader-libs/`.

The 27 Fabric targets are registered in `settings.gradle.kts` and `build.gradle.kts`.
Older dependency pins are in the [compatibility matrix](versions/vulkanmod/compatibility/build-targets.json);
built-in Vulkan pins remain in `gradle.properties`. The primary short launch command targets 26.4:

```properties
minecraft_version=26.4
```

## Run Client

```powershell
.\gradlew.bat runClient
```

The dev run uses the configured Minecraft version and Fabric API in `gradle.properties`.
Its game directory is `run/26.4`, separate from older development worlds and mods.

For the 26.2 build and development client:

```powershell
.\gradlew.bat :26.2:fabric:build
.\gradlew.bat :26.2:fabric:runClient
```

The 26.2 client uses `run/26.2`. Older targets use the same qualified task names
with their Minecraft version and keep development files in `run/<version>`.

## Minecraft 26.4 Port

The 26.4 build uses the new RenderPearl render-pass layouts, pipeline compiler and
transparency passes. It shares shaders, AA settings and native bridges with 26.3.
Use the [26.4 validation notes](docs/fabric-26.4-implementation-validation.md) for
tested versions and instructions for running the packaged client.

## Minecraft 26.3 Port

- GPU adapters and mixins use RenderPearl's API, frontend, and Vulkan backend packages.
- Keyboard and mouse handling use Minecraft's SDL-compatible `InputConstants`.
- Render targets specify color and depth formats explicitly.
- MSAA selects compiled pipeline variants in the RenderPearl frontend. Sample count and
  alpha-to-coverage metadata follow each variant into asynchronous native compilation.
- FSR captures opaque scene color outside an active render pass, for both classic and
  improved transparency.
- All bundled fragment shaders use GLSL 450 and explicit input/output locations. The
  test suite compiles them to SPIR-V using RenderPearl's Vulkan 1.2 requirements.
- MSAA resolves opaque depth before the single-sample improved-transparency passes.
  Sky rendering follows the current scene target across sample-count changes and resizing.
- SSAA integrates the complete source-pixel footprint, including fractional scales,
  instead of discarding supersamples through a four-texel linear downsample.
- FSR1 uses AMD's reference FP32 EASU. NIS uses NVIDIA's reference SDR coefficient
  bank and directional filters adapted to a fragment pass. Their reconstruction
  passes leave sharpening to the independent user control.
- Temporal reprojection uses camera-relative matrices, Vulkan reverse-Z depth, and
  previous-minus-current pixel motion. Coordinates are subtracted in double precision
  before upload, and clear-depth sky preserves rotation without translation parallax.
- TAA, FSR and DLSS overlay depth-validated motion from matched entity-model, item and moving-block
  vertices. Stable block-entity submissions can also contribute animated model geometry. Unsupported
  geometry relies on camera reprojection. DLSS receives color, depth, motion and output.
  FSR additionally consumes reactive and composition masks.
- FSR1/NIS receive configurable pre-AA. SSAA defaults to linear-light area integration, with a tent
  filter and legacy encoded-light choice. TAA resolves current/history samples onto an unjittered grid.
- Inactive scene targets are released, and native render features retire after GPU completion.
- Frame generation receives presentation-oriented color, depth and motion, including matching world
  overlays in the HUD-less image. This corrects an upside-down input that prevented useful interpolation.

## Fabric 26.3 Quality Verification

Validated on Windows x64 with an RTX 3060 Ti, NVIDIA driver 591.86, and Java 25.
The automated suite includes all shipped fragment shaders compiled to Vulkan 1.2 SPIR-V
and reprojection tests at ordinary coordinates and near the world border.

Runtime checks exercised every exposed mode, spatial and temporal quality changes,
window/fullscreen resizing, classic and improved transparency, glass, water, clouds,
cutout geometry, entities, underwater rendering, and the night sky. Real Streamline
DLSS evaluation and FidelityFX frame interpolation were verified through native logs.
GPU readback near x=29,999,900 measured stationary motion below 0.000015 pixels with
no non-finite values. GPU checkerboard tests of SSAA at 2.125x, 4x, and 8x matched
area-weighted reference output within one 8-bit color level.

These checks cover the tested configuration; other GPUs, drivers, render backends,
and third-party renderer combinations still need their own verification. Spatial
methods retain their normal limitations on temporal shimmer, and temporal methods
can still lose detail at low internal resolutions or around disocclusion.

The audit implementation and follow-up evidence are documented in
[the implementation and validation notes](docs/fabric-26.3-implementation-validation.md), including
enlarged game captures, stationary TAA measurements, actual generated-frame captures and remaining
coverage limits. Sparse, nonblocking GPU pass timestamps are included when metrics recording is enabled.

## Porting Guide For Other Jars

When syncing a sibling jar branch:

1. Keep `client.config` mode semantics compatible unless a feature truly cannot exist.
2. Keep `client.render.api` target/pass vocabulary as close as possible.
3. Replace the branch-specific platform facade.
4. Replace mixin descriptors in `mixin/client`.
5. Replace or adapt backend controller packages where Minecraft resource ownership changed.
6. Avoid adding runtime checks for unrelated branches.

## Current Renderer Notes

The anti-aliasing settings include a Credits and Licenses screen with developer attribution,
NVIDIA attribution, the Streamline interface license, and available license notices copied with a user-imported DLSS runtime.
The proprietary NVIDIA runtime remains subject to its accompanying license; the mod's own
license does not grant rights to it. NVIDIA's release notification and applicable written
approval of proposed trademark uses remain separate release requirements.

NVIDIA RTX™ — DLSS Super Resolution. DLSS Super Resolution uses NVIDIA's DLSS SDK and NVIDIA
Streamline. NVIDIA and NVIDIA RTX are trademarks and/or registered trademarks of NVIDIA
Corporation in the United States and other countries. This software contains source code
provided by NVIDIA Corporation. NVIDIA runtime components are governed by their accompanying
licenses. This proposed credit is included in the pending NVIDIA release review.

- Scene-only effects are applied after 3D world rendering and before HUD/menu rendering.
- Internal-resolution modes temporarily redirect Minecraft's main render target.
- Anti-aliasing is blocked unless Minecraft reports an active Vulkan device.
- MSAA uses native Vulkan multisampled scene textures and resolves into Minecraft's main target after world rendering. Cutout textures keep Minecraft's binary alpha behavior by default, with optional alpha-to-coverage for players who prefer smoother cutout edges.
- TAA uses jitter, a persistent history target, and dynamic uniforms.
- DLSS redirects world rendering to a Streamline-selected internal-resolution target. Players connect the Windows x64 production runtime through Set up DLSS; NVIDIA DLLs are excluded from public jars. A documented custom-engine Project ID is used when no NVIDIA-issued application ID exists.
- FSR2/FSR3 load the bundled FidelityFX Vulkan runtime for the host platform and can be overridden with explicit native paths. FSR3 Frame Generation on Windows x64 uses the SDK replacement swapchain, dedicated queue roles, per-present interpolation state, and a HUD-less scene image.
- Dynamic uniforms are uploaded through writable GPU buffers when Minecraft's post-chain uniforms are immutable.

## Development Principles

- Prefer explicit render target ownership.
- Keep pass ids stable and readable.
- Keep shader constants documented in Java or JSON when they affect visible tuning.
- Keep UI labels in lang files and UI adapters, not core enums.
- Keep branch-specific hooks close to the branch-specific platform or renderer adapter.
- Treat crashes on unsupported Minecraft targets as metadata/versioning problems, not runtime feature toggles.

## Verification Checklist

Check each affected Fabric version before release.

```text
.\gradlew.bat build
.\gradlew.bat runClient
Open Video Settings
Open Anti Aliasing Settings
Cycle modes from Off through TAA
Enter a world
Toggle edge debug with F3+K
Resize the window
Return to Video Settings after entering a world
Check latest.log for mixin or renderer errors
```

## Future Work

- Keep this branch structurally synced with sibling jar branches.
- Add automated smoke checks per jar family.
- Keep common config and pass-planning behavior synchronized across branches.

## Intel XeSS

The Windows x64 jar includes Intel XeSS Super Resolution with Native Anti-Aliasing and all six upscaling presets. It uses Intel's unmodified cross-vendor Vulkan runtime and works on compatible NVIDIA/AMD GPUs, including RTX 3060 Ti. Choose it in the existing method dropdown; no separate runtime download is needed. See [XeSS setup and quality controls](docs/xess-setup.md).
