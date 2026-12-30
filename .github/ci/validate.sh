#!/usr/bin/env bash
set -euo pipefail

# Exercise the actual Vulkan command paths with Mesa's CPU driver on the hosted VM.
if ! compgen -G '/usr/share/vulkan/icd.d/lvp_icd*.json' >/dev/null; then
  sudo apt-get update -qq
  sudo apt-get install -y --no-install-recommends libvulkan1 mesa-vulkan-drivers
fi
icds=(/usr/share/vulkan/icd.d/lvp_icd*.json)
test -f "${icds[0]}"
export VK_DRIVER_FILES="${icds[0]}"
./gradlew --no-daemon --max-workers=2 -Dorg.gradle.java.home="$JAVA_HOME" \
  -PgpuValidation=true :common:check :vulkanmod:check :verifyVulkanModJars
python .github/ci/reports.py versions/vulkanmod/build
