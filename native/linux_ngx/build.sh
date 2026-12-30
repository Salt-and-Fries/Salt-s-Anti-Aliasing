#!/usr/bin/env bash
# Build a private JNI library from the player's own NVIDIA SDK. Never stage it in redist.
set -euo pipefail
sdk=$(realpath "$1")
out=$(realpath -m "$2")
arch=$(uname -m)
case "$arch" in
    x86_64) digest=d3c50bb0d9624fc35e502a8e929b8fc1e2b505017ebdb84c0d5b627e11a235df ;;
    aarch64) digest=10c80307bc124e7102510003f757d8085e9a2be7af2c6608411f417bcee28b14 ;;
    *) echo "The NGX SDK requires x86_64 or aarch64." >&2; exit 2 ;;
esac
test "$(git -C "$sdk" rev-parse HEAD)" = 9981c6350dc58c0ce21f024fd65e31e851c31689
lib="$sdk/lib/Linux_$arch"
echo "$digest  $lib/libnvsdk_ngx.a" | sha256sum -c -
test -f "$lib/rel/libnvidia-ngx-dlss.so.310.9.16"
mkdir -p "$out"
temp=$(mktemp -d "$out/.ngx.XXXXXX")
trap 'rm -f "$temp/libsalts_ngx.so"; rmdir "$temp"' EXIT
"${CXX:-c++}" -std=c++20 -O2 -DNDEBUG -fPIC -fvisibility=hidden -pthread -shared \
  -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" -I"$sdk/include" \
  "$(dirname "$0")/ngx.cpp" "$lib/libnvsdk_ngx.a" -lvulkan -ldl \
  -Wl,--exclude-libs,ALL,-z,defs,-z,relro,-z,now -o "$temp/libsalts_ngx.so"
mv -T "$temp/libsalts_ngx.so" "$out/libsalts_ngx.so"
printf 'SALTS_DLSS_BRIDGE_PATH=%s\nSALTS_DLSS_PLUGIN_PATH=%s\n' "$out/libsalts_ngx.so" "$lib/rel"
