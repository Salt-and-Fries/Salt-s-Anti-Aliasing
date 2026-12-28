# Minecraft 26.4 Fabric · Salt's Anti Aliasing 1.4

Install `salts-anti-aliasing-mc26.4-1.4.jar`, Fabric Loader 0.20.1 or newer and a
matching Fabric API. Use Java 25 and Minecraft's built-in Vulkan backend. The
tested Fabric API was 0.169.4+26.4. Sodium, Iris and Mod Menu remain optional.
DLSS requires the [separate NVIDIA runtime](dlss-setup.md).

## Port design

- `versions/modern` shares the settings, runtime utilities and validation code for
  Minecraft 26.2 through 26.4. The screen adapters handle the different GUI
  extraction and input APIs. Existing user settings use the same schema.
- `versions/renderpearl` contains common 26.3 and 26.4 resources, tests, runtime
  and hooks. Each jar compiles against its own game and optional mod APIs.
  The 26.4 build uses the new fullscreen triangle shader for all 13 post effects.
  The 26.2 and 26.3 jars keep their original fullscreen shader.
- The 26.4 renderer uses explicit layouts and the active subpass for pipeline
  selection. The render-pass cache owns separate sample-count variants and
  releases them during device teardown. Improved Transparency resolves opaque
  color and depth before its single-sample subpasses. The cache omits invalid
  preserve requests before an attachment's first use. RenderPearl descriptor
  pools reserve capacity for input attachments used in transparency subpasses.
  Classic transparency captures opaque FSR color between the solid and
  translucent draws.
- Iris 1.12.4 removed its dynamic pipeline variant. Salt's creates an MSAA
  companion during Iris shader compilation, keeps the original single-sample
  pipeline for fallback and releases both with their Iris owner. The versioned
  Iris hook initializes the required Vulkan structure tag in its device probe.
  Shader-pack AA suppression still uses the player's saved preferences.
- Sodium 0.9.4 uses its current bulk vertex API directly. The 26.3 jar retains
  both Sodium method variants for its supported releases.

## Verification on 2026-12-17

Windows x64, JDK 25.0.3, RTX 3060 Ti, NVIDIA 610.88, 1280 × 720, Vulkan.
The root build verified and collected 26 public Fabric jars. The test results
contain 88 VulkanMod, 220 Minecraft 26.2, 224 Minecraft 26.3 and 225 Minecraft
26.4 tests. All 757 passed without skips. Both RenderPearl targets also rejected
the damaged artifacts in `verifyArtifactFailures`. All 71 asset files in the
26.3 release are present in 26.4 and match after accounting for the fullscreen
shader identifier change. A separate comparison found no missing files or
shader changes in the 26.2 and 26.3 jars compared with 1.3. The SGSR importer
verified both asset families and the 26.4 selection against pinned sources.

| Minecraft | Vulkan profile | Completed | Run ID |
| --- | --- | ---: | --- |
| 26.2 | Built-in Vulkan | 15/15 | `cebbfa47-4ff6-46d4-8356-7349a7f09ff3` |
| 26.3 | Built-in Vulkan | 15/15 | `07643d80-43ed-464e-a499-82727fcbfa82` |
| 26.4 | Classic transparency | 15/15 | `22f983d5-bca5-42b9-8f5a-e1c82346d890` |
| 26.4 | Improved Transparency | 15/15 | `40abd858-326b-4a04-8ea7-9e9f65903624` |
| 26.4 | Sodium 0.9.4 and Mod Menu 22.0.0-rc.1 | 15/15 | `2383d495-1744-4324-8be3-0b5f9b895c51` |
| 26.4 | Sodium 0.9.4, Iris 1.12.4 and BSL v10.1.8 High | 15/15 | `956d78bc-0e64-4ecb-b4e1-7c9a8d7f1b49` |

The public jar SHA-512 in every receipt matches the corresponding 1.4 file in
`build/libs`. The recorded validation log hashes also match. All six sessions
finished with synchronization validation enabled and no Vulkan validation
errors or synchronization hazards. The 26.4 jar SHA-256 is
`6ad5dc402c06222fad9737cdcf17673f004bd62db755e0ee27bb016ca02fe39a`.
A request for 16× MSAA resolved to 8× on this GPU. With BSL active the log
confirmed suppression of both FXAA and TAA. The shader pack remained active
across all 15 cases.

The 15 cases cover Off, FXAA, MSAA, SSAA, SMAA, TAA, NIS, DLSS, XeSS,
SGSR 1 and 2, FSR 1, 2 and 3, and FSR 3 with frame generation. The tests check
the delivered mode, hand resolves, target retirement, SMAA Low and Medium,
edge output, settings navigation, panorama capture and frame-generation
rejection and recovery. The Iris profile checks for a live supported shader
pack in every case. Light blocks illuminate the red and blue reference wall
during its recovery check so that the same color thresholds apply in shadow.
Visual checks covered the settings, MSAA with and without BSL and DLSS
with BSL. These static frames can reveal missing scene content or HUD issues.
They cannot establish motion quality across different shader packs.

## Diagnostics and limits

A separate control launched 26.4 with Sodium, Iris, BSL High and a minimal
Fabric test harness without Salt's. It entered a world and confirmed an active
shader pack. It reproduced the uninitialized device-properties tag in Iris
(`VUID-VkPhysicalDeviceProperties2-sType-sType`), which the 26.4 integration
corrects. Both the control and the full Iris run logged unused shader outputs
and fragment outputs declared but never written. The control exercised one
scene. It does not establish the cause of every warning on every pipeline.
Salt's leaves the shader pack source intact.

One earlier Sodium run stalled at the Fabric test scheduler's initial
synchronization barrier. A fresh launch passed the same checks. Offline
profiles also produce account and Realms warnings. The 23 legacy targets
received packaging checks, with real GPU tests for the shared VulkanMod
backend. In-world retesting for this port covered the three built-in Vulkan
targets.

## Reproduction

Use a JDK 25 shell with the Khronos validation layer installed. Configure
`VK_LAYER_PATH` if the layer is outside the Vulkan loader's search paths.
Replace the DLSS path with a complete supported local runtime.

```powershell
$env:VK_INSTANCE_LAYERS = 'VK_LAYER_KHRONOS_validation'
$env:VK_LAYER_VALIDATE_SYNC = '1'
.\gradlew.bat :build :26.3:fabric:verifyArtifactFailures :26.4:fabric:verifyArtifactFailures -PgpuValidation=true
$testArgs = @(':26.4:fabric:runPackagedClientValidation', '-PvalidateRetirement=true',
    '-PvalidatePanorama=true', '-PdlssRuntimeDirectory=C:/SDKs/Streamline/bin/x64')
.\gradlew.bat @testArgs -PvulkanValidationLogDirectory=build/layers/vanilla
.\gradlew.bat @testArgs -PvulkanValidationLogDirectory=build/layers/oit -PvalidateImprovedTransparency=true
.\gradlew.bat @testArgs -PvulkanValidationLogDirectory=build/layers/menu -PsodiumProfile=stable -PvalidateModMenu=true
.\gradlew.bat @testArgs -PvulkanValidationLogDirectory=build/layers/iris -PsodiumProfile=stable -PvalidateIris=true
```

Before the Iris command, put the BSL zip in
`run/26.4/packaged-validation-sodium-stable-iris/shaderpacks`. In that profile's
`config/iris.properties` set `enableShaders=true` and `shaderPack=BSL_v10.1.8.zip`.
The game and shader pack are external dependencies. The validation mod and
NVIDIA runtime are excluded from the public jar.

Each launch records the public jar SHA-512 and validation log SHA-256 in
`salts-validation-receipt.json` under its own run directory. These are functional
checks on one GPU with the standard Vulkan presentation path. They provide
no FPS comparison, physical scanout measurement, DXGI presentation coverage
or qualification of other drivers, GPUs or shader packs. See the
[Minecraft 26.4 release notes](https://www.minecraft.net/en-us/article/minecraft-java-edition-26-4)
for the optional Windows presentation path.
