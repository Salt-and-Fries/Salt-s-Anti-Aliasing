#!/usr/bin/env bash
set -euo pipefail
# The focused hosted jobs have no RTX device or Windows presentation backend.
# Keep the default game test and the GPU workflow on the full hardware suite.
if ! compgen -G '/usr/share/vulkan/icd.d/lvp_icd*.json' >/dev/null; then
  sudo apt-get update -qq
  sudo apt-get install -y --no-install-recommends libvulkan1 mesa-vulkan-drivers
fi
icds=(/usr/share/vulkan/icd.d/lvp_icd*.json)
test -f "${icds[0]}"
export VK_DRIVER_FILES="${icds[0]}" ALSOFT_DRIVERS=null
./gradlew --no-daemon --max-workers=2 -Dorg.gradle.java.home="$JAVA_HOME" \
  -PciMinecraft=26.3 -PportableGameTest :26.3:fabric:runClientGameTest "$@"
