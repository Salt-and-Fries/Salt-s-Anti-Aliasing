#!/usr/bin/env bash
set -euo pipefail
sudo apt-get update -qq
sudo apt-get install -y --no-install-recommends libvulkan-dev mesa-vulkan-drivers vulkan-validationlayers
icds=(/usr/share/vulkan/icd.d/lvp_icd*.json)
test -f "${icds[0]}"
{
    echo "VK_DRIVER_FILES=${icds[0]}"
    echo "GPU_VALIDATION=true"
    echo "SALTS_FSR_TEST_VULKAN=true"
    echo "VK_INSTANCE_LAYERS=VK_LAYER_KHRONOS_validation"
    echo "VK_LAYER_ENABLES=VK_VALIDATION_FEATURE_ENABLE_SYNCHRONIZATION_VALIDATION_EXT"
} >> "$GITHUB_ENV"

# Verify both Linux ABIs, once per host. Keep NGX and the locally linked
# test library outside the checkout, the jar and every published artifact.
if [[ "$MC" == "26.4.1" ]]; then
    sdk="$RUNNER_TEMP/dlss-sdk"
    arch=$(uname -m)
    git init -q "$sdk"
    git -C "$sdk" remote add origin https://github.com/NVIDIA/DLSS.git
    git -C "$sdk" fetch --depth=1 --filter=blob:none origin 9981c6350dc58c0ce21f024fd65e31e851c31689
    git -C "$sdk" sparse-checkout set --no-cone /include/ "/lib/Linux_$arch/libnvsdk_ngx.a" \
        "/lib/Linux_$arch/rel/libnvidia-ngx-dlss.so.310.9.16" /LICENSE.txt
    git -C "$sdk" checkout -q --detach FETCH_HEAD
    bash native/linux_ngx/build.sh "$sdk" "$RUNNER_TEMP/dlss-test"
    echo "SALTS_TEST_NGX_BRIDGE=$RUNNER_TEMP/dlss-test/libsalts_ngx.so" >> "$GITHUB_ENV"
    echo "SALTS_TEST_NGX_RUNTIME=$sdk/lib/Linux_$arch/rel" >> "$GITHUB_ENV"
fi
