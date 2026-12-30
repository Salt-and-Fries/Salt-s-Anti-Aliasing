#!/usr/bin/env bash
# Run the actual older renderer, including real X11 resize events and transfer/draw hazards.
set -euo pipefail
sdk=1.4.370.0
folder="$RUNNER_TEMP/vulkan-validation"
mkdir -p "$folder"
(
    cd "$folder"
    curl --retry 3 -fsSL "https://sdk.lunarg.com/sdk/download/$sdk/linux/vulkansdk-linux-x86_64-$sdk.tar.xz" -o sdk.tar.xz
    echo 'bb620dd5874ca198e07aebaff9a5824af6dc15074927dc93c43dc525bf42fdc4  sdk.tar.xz' | sha256sum -c -
    tar -xJf sdk.tar.xz "$sdk/x86_64/lib/libVkLayer_khronos_validation.so" \
        "$sdk/x86_64/share/vulkan/explicit_layer.d/VkLayer_khronos_validation.json"
)
export VK_LAYER_PATH="$folder/$sdk/x86_64/share/vulkan/explicit_layer.d"
export VK_INSTANCE_LAYERS=VK_LAYER_KHRONOS_validation
export VK_LAYER_VALIDATE_SYNC=1 VK_LAYER_SYNCVAL_FULL_VALIDATION=1
export VK_LAYER_SYNCVAL_SHADER_ACCESSES_HEURISTIC=1 VK_LAYER_SYNCVAL_LOAD_OP_AFTER_STORE_OP_VALIDATION=1
export VK_LAYER_SYNCVAL_MESSAGE_EXTRA_PROPERTIES=1
export ALSOFT_DRIVERS=null XDG_SESSION_TYPE=x11
unset WAYLAND_DISPLAY VK_LAYER_ENABLES
modes=OFF,MSAA,FXAA,SMAA,SSAA,TAA,NIS_UPSCALE,FSR1_UPSCALE,SGSR1_UPSCALE,SGSR2_SUPER_RESOLUTION,FSR2_SUPER_RESOLUTION,FSR3_SUPER_RESOLUTION
xvfb-run -a -s "-screen 0 1920x1080x24" bash -ec '
    openbox --sm-disable > "$RUNNER_TEMP/openbox.log" 2>&1 &
    wm=$!
    trap "kill $wm 2>/dev/null || true" EXIT
    "$@"
' -- bash gradlew --no-daemon --max-workers=2 -PciMinecraft="$MC" \
    -PvulkanValidationLogDirectory="$PWD/build/validation" "-PvulkanValidationModes.$MC=$modes" \
    ":$MC:fabric:runPackagedClientValidation"
python3 - "$MC" "$modes" <<'PY'
from pathlib import Path
import json, sys
mc, modes = sys.argv[1:]
proof = json.loads(Path(f"run/{mc}/packaged-validation/salts-validation-receipt.json").read_bytes())
result = proof["result"]
if (proof["minecraft"] != mc or not proof["synchronizationValidated"] or result["status"] != "PASS"
        or result["skipped"] or len(result["completed"]) != 12 or set(proof["requested"]) != set(modes.split(","))):
    raise SystemExit(f"Incomplete VulkanMod validation for {mc}")
print(f"{mc} passed all 12 cases with synchronization validation.")
PY
