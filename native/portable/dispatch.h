#pragma once
// FidelityFX makes eight calls outside its own device dispatch table.
// Use the game's Vulkan instance for these as well, including on MoltenVK.
#define VK_NO_PROTOTYPES
#include <vulkan/vulkan.h>

#define SALTS_VK_CALLS(X) \
    X(vkGetDeviceProcAddr) \
    X(vkCreateBuffer) \
    X(vkEnumerateDeviceExtensionProperties) \
    X(vkGetPhysicalDeviceFeatures) \
    X(vkGetPhysicalDeviceFeatures2) \
    X(vkGetPhysicalDeviceProperties) \
    X(vkGetPhysicalDeviceProperties2) \
    X(vkGetPhysicalDeviceMemoryProperties)

#define DECLARE_PROC(name) inline PFN_##name name = nullptr;
SALTS_VK_CALLS(DECLARE_PROC)
#undef DECLARE_PROC
