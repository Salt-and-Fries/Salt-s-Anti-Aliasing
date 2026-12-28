# Verifying the native payload

The release contract lives in `native/required-payload.json`. It lists the mandatory DLLs, their ABI, all required JNI and runtime exports, licenses and notices. The separate `native/build-attestation.json` records the build and its test results. Source digests normalize CRLF to LF. The staged DLLs and notices are compared byte for byte. The build record documents a local build and is unsigned.

For a native update, use a clean Windows x64 build with the JDK, CMake and SDK versions in the record. Follow the instructions in each bridge directory. Use the four independent CMake build directories below, enable `SALTS_FSR_BUILD_TESTS` and `SALTS_DLSS_BUILD_TESTS`, and build the FidelityFX runtime using `native/fsr_bridge/Build-FidelityFxRuntime.ps1`. Stage the outputs in `native/redist`. Keep the exact patched FidelityFX SDK checkout used for the runtime and bridge. A Vulkan device with spare presentation queues and a discoverable Khronos validation layer is required.

```powershell
python tools/attest_native.py --sdk-build build/ffx-runtime --fsr build/fsr_bridge --dlss build/dlss_bridge --xess build/xess_bridge
.\gradlew.bat :26.3:fabric:verifyArtifactFailures :26.4:fabric:verifyArtifactFailures collectJars
```

The Python command compares staged outputs against the four build directories, checks the pinned SDK worktree against the patch and inspects DLL exports with the build toolchain. It rebuilds the test targets and runs the concurrent proxy fault tests with synchronization validation, bridge lifetime and capture tests, and DLSS layer tests. It only writes a record if all checks pass. Review this record alongside the source and binary changes.

Every public jar verification checks required paths, Windows x64 PE headers, hashes, the native source inventory and the complete native method names from the compiled Java classes. Matching names alone cannot verify signatures. The JNI ABI handshake and live bridge tests cover that separate concern. Each of the 26.3 and 26.4 checks also loads the packaged Iris plugin with the mixin interfaces and queries both the supported and absent lists. The negative task mutates disposable copies of a valid jar and requires rejection for a missing AMD runtime, a changed FSR bridge and a missing dynamic Iris mixin. A separate fixture drops an expected JNI method from the manifest. The Gradle checks use the recorded results and run without a Windows compiler or a local SDK checkout.
