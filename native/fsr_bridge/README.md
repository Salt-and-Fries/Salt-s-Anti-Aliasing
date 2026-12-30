# Salt's Anti Aliasing FSR Bridge

For Linux and macOS, see the [portable Vulkan build](../../docs/desktop-platforms.md#rebuilding-fsr).
The instructions below cover Windows x64, including its frame generation presenter.

The release jar bundles the Windows x64 bridge DLL and AMD FidelityFX SDK v1.x Vulkan runtime under
`assets/salts_anti_aliasing/native/windows-x86_64/`. At runtime the mod extracts those files to
`.minecraft/salts_anti_aliasing/native/<version>/...` and loads the bridge from there.

This native project is still useful for maintainers and for users who want to override the bundled
runtime with locally built or newer binaries.

Example Windows x64 build:

```powershell
cmake -S native/fsr_bridge -B build/fsr_bridge `
  -DSALTS_FSR_WITH_FFX_SDK=ON `
  -DSALTS_FFX_SDK=C:/SDKs/FidelityFX-SDK-1.1.4 `
  -DSALTS_VULKAN_HEADERS=C:/SDKs/Vulkan-Headers
cmake --build build/fsr_bridge --config Release
```

Release builds use the FidelityFX SDK 1.1.4 headers (tag `v1.1.4`, commit
`c6efa6bf7f2027b3ec94f28578bb5965eabb9e55`). SDK support defaults to `ON` so an
accidental stub bridge cannot be mistaken for a working release binary.

The bundled AMD runtime is rebuilt from that pinned source with
`patches/fidelityfx-1.1.4-vulkan-correctness.patch`. This corrects the SDK's
static line width, the presenter thread's binary-semaphore image indexing, and
duplicate allocation of those semaphores during swapchain initialization.
The patched proxy also frees the SDK's device-global UI/debug composition caches
after draining presentation threads and queues, including direct exit with FG enabled.
Rebuild it with `Build-FidelityFxRuntime.ps1 -SdkPath <checkout> -BuildDirectory <build>`
using an installed Vulkan SDK (or supply `-VulkanIncludeDirectory` and
`-VulkanImportLibrary`). Keep the patch, DLL and MIT notice together when updating.
The shared device explicitly enables the FG storage-image read/write features;
unsupported devices retain FSR upscaling and report frame generation unavailable.

Runtime configuration can be supplied with either config JSON fields or these overrides. Explicit
bridge/runtime overrides take precedence over the bundled DLLs:

```text
salts.fsr.bridgePath / SALTS_FSR_BRIDGE_PATH
salts.fsr.runtimePath / SALTS_FSR_RUNTIME_PATH
salts.fsr.logPath / SALTS_FSR_LOG_PATH
```

`runtimePath` may point directly to `amd_fidelityfx_vk.dll` or to the SDK/runtime directory that
contains it. If neither bridge nor runtime path is configured, the bundled Windows x64 runtime is
used automatically when available.

FSR3 frame generation is intentionally separate from FSR3 super resolution. The bridge only reports
frame generation as ready after the FidelityFX Vulkan frame-generation swapchain wraps Minecraft's
swapchain and the frame-generation context is created. If the SDK runtime, GPU, driver, surface, or
queue layout cannot support that, Minecraft falls back to its normal swapchain and the FSR3+FG option
stays unavailable rather than silently behaving like plain FSR3 upscaling.

The Vulkan frame-generation swapchain receives four distinct queue handles: Minecraft's graphics
queue plus private async-compute, presentation, and image-acquire queues reserved before device
creation. The presentation queue is revalidated against the real window surface. Devices or drivers
that cannot expose those queues keep FSR2/FSR3 upscaling available but do not advertise frame
generation.

Frame interpolation currently uses FidelityFX's synchronous workload mode. This is the SDK's
lower-memory path and avoids making HUD-less resource lifetimes depend on an overlapping async frame;
the dedicated async-compute role is still reserved and validated for the replacement swapchain.

Keep `native/redist/windows-x86_64/LICENSE-AMD-FidelityFX.txt` in sync with the bundled AMD runtime.

The audit implementation adds native feature retirement and presentation-oriented motion/depth
inputs. Rebuild the bridge together with the Java mod when using custom overrides; older bridges
cannot provide the corrected frame-generation input contract.

For diagnostic presentation capture, set `SALTS_FSR_CAPTURE_DIR` to an existing writable location
before launching Minecraft. The opt-in callback preserves the SDK's default no-separate-UI copy and
captures up to 48 actual presentation callbacks after warm-up, plus the presentation and HUD-less
inputs. Readbacks are bounded to approximately 256 MiB plus two input images. They flush on context
teardown or the diagnostic JNI flush, after waiting for SDK/GPU completion. PPM files and JSON metadata
include generated/rendered flags, frame IDs and CPU callback times. Those times are not monitor
scanout times or input-latency measurements. Leave this variable unset for ordinary play and profiling.

Presentation draining also waits for the SDK presenter CPU to finish its Vulkan queue
calls; a GPU timeline signal alone occurs before vkQueuePresentKHR returns.

## Bridge and presentation verification

JNI ABI 1 negotiates the required entry points and the named Java frame fields
before device initialization. File and directory selections resolve to one
absolute runtime path. A bridge already loaded into the JVM requires a restart
to change. An explicit runtime without the checked presentation extension can
still provide FSR 2/3 upscaling. Frame generation needs the patched runtime.
The optional log path accepts an append-only file or an existing directory.

Build-FidelityFxRuntime.ps1 links the runtime's static backend into a Win32
Vulkan swapchain test. Two independent client processes each exercise 61 cases
across game and present queue composition. The suite injects partial allocation,
acquisition, command recording, queue submission and presentation failures.
The public provider is tested with denied outer and inner allocations. Both
composition modes reject failed UI callbacks with interpolation disabled.
A test generation callback records a real Vulkan image write, without requiring
upscaler input. A rejected callback must present only the real image and reset
history. Tests count accepted and generated frames after immediate drains and
after 12 overlapping game frames. The 30-second watchdog covers both clients,
including worker shutdown. Set SALTS_VALIDATE_PRESENT=1 with a discoverable
VK_LAYER_KHRONOS_validation to enable synchronization validation.

Configure the bridge with -DSALTS_FSR_BUILD_TESTS=ON and run
ctest --test-dir build/fsr_bridge -C Release --no-tests=error -V for
graphics-only retirement, failed completion, missing symbol and diagnostic
capture failure tests. A throwing queue probe verifies a clean initialization retry.
The queue delay and device loss in these tests use
injected functions. The proxy test runs on a physical Vulkan device.
