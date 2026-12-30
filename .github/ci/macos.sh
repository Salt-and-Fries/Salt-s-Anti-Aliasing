#!/usr/bin/env bash
# The hosted Macs have no guaranteed Metal device. Run offscreen rendering
# through Google's Vulkan CPU implementation without launching a browser.
set -euo pipefail
case "$(uname -m)" in
    x86_64) platform=mac-x64; sha=07deeee4d25bd2e561f7c5c215dd777e0d691f2088956f73d473323a8d3075a8 ;;
    arm64) platform=mac-arm64; sha=8f64b835cbc04ab0a6f6cf014fcf5b1acd97bc386045e96d5e3d8fddc9714a54 ;;
    *) exit 2 ;;
esac
cd "$RUNNER_TEMP"
curl --fail --retry 3 -sSL -o shell.zip \
    "https://storage.googleapis.com/chrome-for-testing-public/159.0.8154.112/$platform/chrome-headless-shell-$platform.zip"
echo "$sha  shell.zip" | shasum -a 256 -c -
unzip -q -j shell.zip "chrome-headless-shell-$platform/libvk_swiftshader.dylib"
lipo libvk_swiftshader.dylib -verify_arch "$(uname -m)"
{
    echo "SALTS_TEST_VULKAN_LIBRARY=$RUNNER_TEMP/libvk_swiftshader.dylib"
    echo "SALTS_FSR_TEST_VULKAN=true"
    echo "GPU_VALIDATION=true"
} >> "$GITHUB_ENV"
