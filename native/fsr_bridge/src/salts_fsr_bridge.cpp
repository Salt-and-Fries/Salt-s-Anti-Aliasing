#include <jni.h>
#include <chrono>
#include <cmath>
#include <stdexcept>
#include <cstdlib>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <map>

#include <algorithm>
#include <cstdint>
#include <cstring>
#include <iterator>
#include <limits>
#include <mutex>
#include <string>
#include <vector>

#if defined(_WIN32)
#include <windows.h>
#else
#include <dlfcn.h>
#endif

#if defined(SALTS_FSR_WITH_FFX_SDK)
#include <vulkan/vulkan.h>
#include <ffx_api/ffx_api.h>
#include <ffx_api/ffx_upscale.h>
#include <ffx_api/ffx_framegeneration.h>
#include <ffx_api/vk/ffx_api_vk.h>
#endif

namespace {
struct DrainFailure : std::runtime_error { using std::runtime_error::runtime_error; };

void throw_java(JNIEnv* env, const char* type, const char* message) {
    if (!env->ExceptionCheck()) {
        if (auto clazz = env->FindClass(type)) env->ThrowNew(clazz, message);
    }
}

// No C++ exception may cross a JNI boundary. A completion failure must
// stop the renderer, never trigger the normal recoverable fallback.
template<class Result, class Operation> Result guarded(JNIEnv* env, Operation operation) {
    try {
        return operation();
    } catch (const DrainFailure& e) {
        throw_java(env, "org/betterLostItems/salts_anti_aliasing/client/render/vulkan/fsr/NativeDrainException", e.what());
    } catch (const std::exception& e) {
        throw_java(env, "java/lang/IllegalStateException", e.what());
    } catch (...) {
        throw_java(env, "java/lang/IllegalStateException", "Unknown FSR bridge failure");
    }
    return Result();
}

// One descriptor per frame. Negotiate every required field name and type once;
// unused image views, opaque mask inputs and Java frame counters stay in Java.
struct FrameFields {
    jfieldID command_buffer{};
    jfieldID fsr_version{};
    jfieldID frame_generation{};
    jfieldID input_color_image{};
    jfieldID output_color_image{};
    jfieldID depth_image{};
    jfieldID motion_vector_image{};
    jfieldID reactive_mask_image{};
    jfieldID transparency_mask_image{};
    jfieldID hudless_color_image{};
    jfieldID render_width{};
    jfieldID render_height{};
    jfieldID output_width{};
    jfieldID output_height{};
    jfieldID jitter_x{};
    jfieldID jitter_y{};
    jfieldID reset_history{};
    jfieldID motion_vector_scale_x{};
    jfieldID motion_vector_scale_y{};
    jfieldID sharpness{};
    jfieldID frame_time_delta_ms{};
    jfieldID camera_near{};
    jfieldID camera_far{};
    jfieldID camera_fov_y{};
    jfieldID view_space_to_meters{};
    jfieldID camera_position_x{};
    jfieldID camera_position_y{};
    jfieldID camera_position_z{};
    jfieldID camera_up_x{};
    jfieldID camera_up_y{};
    jfieldID camera_up_z{};
    jfieldID camera_right_x{};
    jfieldID camera_right_y{};
    jfieldID camera_right_z{};
    jfieldID camera_forward_x{};
    jfieldID camera_forward_y{};
    jfieldID camera_forward_z{};

    bool resolve(JNIEnv* env, jclass type) {
        return (command_buffer = env->GetFieldID(type, "commandBuffer", "J")) &&
               (fsr_version = env->GetFieldID(type, "fsrVersion", "I")) &&
               (frame_generation = env->GetFieldID(type, "frameGeneration", "Z")) &&
               (input_color_image = env->GetFieldID(type, "inputColorImage", "J")) &&
               (output_color_image = env->GetFieldID(type, "outputColorImage", "J")) &&
               (depth_image = env->GetFieldID(type, "depthImage", "J")) &&
               (motion_vector_image = env->GetFieldID(type, "motionVectorImage", "J")) &&
               (reactive_mask_image = env->GetFieldID(type, "reactiveMaskImage", "J")) &&
               (transparency_mask_image = env->GetFieldID(type, "transparencyMaskImage", "J")) &&
               (hudless_color_image = env->GetFieldID(type, "hudlessColorImage", "J")) &&
               (render_width = env->GetFieldID(type, "renderWidth", "I")) &&
               (render_height = env->GetFieldID(type, "renderHeight", "I")) &&
               (output_width = env->GetFieldID(type, "outputWidth", "I")) &&
               (output_height = env->GetFieldID(type, "outputHeight", "I")) &&
               (jitter_x = env->GetFieldID(type, "jitterX", "F")) &&
               (jitter_y = env->GetFieldID(type, "jitterY", "F")) &&
               (reset_history = env->GetFieldID(type, "resetHistory", "Z")) &&
               (motion_vector_scale_x = env->GetFieldID(type, "motionVectorScaleX", "F")) &&
               (motion_vector_scale_y = env->GetFieldID(type, "motionVectorScaleY", "F")) &&
               (sharpness = env->GetFieldID(type, "sharpness", "F")) &&
               (frame_time_delta_ms = env->GetFieldID(type, "frameTimeDeltaMs", "F")) &&
               (camera_near = env->GetFieldID(type, "cameraNear", "F")) &&
               (camera_far = env->GetFieldID(type, "cameraFar", "F")) &&
               (camera_fov_y = env->GetFieldID(type, "cameraFovY", "F")) &&
               (view_space_to_meters = env->GetFieldID(type, "viewSpaceToMeters", "F")) &&
               (camera_position_x = env->GetFieldID(type, "cameraPositionX", "F")) &&
               (camera_position_y = env->GetFieldID(type, "cameraPositionY", "F")) &&
               (camera_position_z = env->GetFieldID(type, "cameraPositionZ", "F")) &&
               (camera_up_x = env->GetFieldID(type, "cameraUpX", "F")) &&
               (camera_up_y = env->GetFieldID(type, "cameraUpY", "F")) &&
               (camera_up_z = env->GetFieldID(type, "cameraUpZ", "F")) &&
               (camera_right_x = env->GetFieldID(type, "cameraRightX", "F")) &&
               (camera_right_y = env->GetFieldID(type, "cameraRightY", "F")) &&
               (camera_right_z = env->GetFieldID(type, "cameraRightZ", "F")) &&
               (camera_forward_x = env->GetFieldID(type, "cameraForwardX", "F")) &&
               (camera_forward_y = env->GetFieldID(type, "cameraForwardY", "F")) &&
               (camera_forward_z = env->GetFieldID(type, "cameraForwardZ", "F"));
    }
};
FrameFields fields;

std::mutex g_mutex;
bool g_initialized = false;
bool g_upscaling_supported = false;
bool g_frame_generation_ready = false;

#if defined(SALTS_FSR_WITH_FFX_SDK)
#if defined(_WIN32)
using ModuleHandle = HMODULE;
#else
using ModuleHandle = void*;
#endif

ModuleHandle g_ffx_module = nullptr;
ModuleHandle g_vulkan_module = nullptr;
PfnFfxCreateContext g_ffx_create_context = nullptr;
PfnFfxDestroyContext g_ffx_destroy_context = nullptr;
PfnFfxConfigure g_ffx_configure = nullptr;
PfnFfxQuery g_ffx_query = nullptr;
PfnFfxDispatch g_ffx_dispatch = nullptr;
PFN_vkGetInstanceProcAddr g_vk_get_instance_proc_addr = nullptr;
PFN_vkGetDeviceProcAddr g_vk_get_device_proc_addr = nullptr;
PFN_vkGetPhysicalDeviceSurfaceSupportKHR g_vk_get_physical_device_surface_support_khr = nullptr;
PFN_vkGetPhysicalDeviceQueueFamilyProperties g_vk_get_physical_device_queue_family_properties = nullptr;
PFN_vkQueueWaitIdle g_vk_queue_wait_idle = nullptr;

VkInstance g_vk_instance = VK_NULL_HANDLE;
VkPhysicalDevice g_vk_physical_device = VK_NULL_HANDLE;
VkDevice g_vk_device = VK_NULL_HANDLE;
VkQueue g_vk_graphics_queue = VK_NULL_HANDLE;
uint32_t g_vk_graphics_queue_family = 0;
VkQueue g_vk_frame_generation_async_compute_queue = VK_NULL_HANDLE;
uint32_t g_vk_frame_generation_async_compute_queue_family = 0;
VkQueue g_vk_frame_generation_present_queue = VK_NULL_HANDLE;
uint32_t g_vk_frame_generation_present_queue_family = 0;
VkQueue g_vk_frame_generation_image_acquire_queue = VK_NULL_HANDLE;
uint32_t g_vk_frame_generation_image_acquire_queue_family = 0;
bool g_frame_generation_queues_available = false;

ffxContext g_upscale_context = nullptr;
ffxContext g_frame_generation_context = nullptr;
ffxContext g_frame_generation_swapchain_context = nullptr;
ffxQueryDescSwapchainReplacementFunctionsVK g_swapchain_replacement_functions{};
VkSwapchainKHR g_frame_generation_swapchain = VK_NULL_HANDLE;
uint32_t g_frame_generation_display_width = 0;
uint32_t g_frame_generation_display_height = 0;
uint32_t g_frame_generation_backbuffer_format = FFX_API_SURFACE_FORMAT_UNKNOWN;
uint32_t g_frame_generation_swapchain_width = 0;
uint32_t g_frame_generation_swapchain_height = 0;
uint32_t g_frame_generation_swapchain_backbuffer_format = FFX_API_SURFACE_FORMAT_UNKNOWN;
uint64_t g_frame_generation_last_configured_frame_id = 0;
uint64_t g_frame_generation_pending_frame_id = 0;
bool g_frame_generation_last_configured_frame_id_initialized = false;
bool g_frame_generation_prepared_for_present = false;
bool g_frame_generation_reset_required = true;
using PresentStatistics = void (*)(VkSwapchainKHR, uint64_t*);
PresentStatistics g_present_statistics = nullptr;
uint64_t g_fsr2_version_id = 0;
uint64_t g_fsr3_version_id = 0;
bool g_frame_generation_provider_available = false;
bool g_frame_generation_swapchain_provider_available = false;
int g_context_fsr_version = 0;
uint32_t g_context_max_render_width = 0;
uint32_t g_context_max_render_height = 0;
uint32_t g_context_max_output_width = 0;
uint32_t g_context_max_output_height = 0;

#include "present_capture.h"

std::wstring to_wstring(JNIEnv* env, jstring value) {
    if (value == nullptr) {
        return {};
    }

    const jchar* chars = env->GetStringChars(value, nullptr);
    if (chars == nullptr) {
        return {};
    }

    const jsize length = env->GetStringLength(value);
    std::wstring result(reinterpret_cast<const wchar_t*>(chars), static_cast<size_t>(length));
    env->ReleaseStringChars(value, chars);
    return result;
}

#if defined(_WIN32)
ModuleHandle load_library_path(const std::wstring& path) {
    if (!std::filesystem::path(path).is_absolute()) return nullptr;
    HMODULE module = LoadLibraryExW(path.c_str(), nullptr,
            LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_DEFAULT_DIRS);
    if (!module) return nullptr;
    wchar_t loaded[32768]{};
    DWORD length = GetModuleFileNameW(module, loaded, static_cast<DWORD>(std::size(loaded)));
    std::error_code error;
    if (!length || length == std::size(loaded) || !std::filesystem::equivalent(path, loaded, error)) {
        FreeLibrary(module);
        return nullptr;
    }
    return module;
}

void* load_symbol(ModuleHandle module, const char* name) {
    return module == nullptr ? nullptr : reinterpret_cast<void*>(GetProcAddress(module, name));
}

void unload_library(ModuleHandle module) {
    if (module != nullptr) {
        FreeLibrary(module);
    }
}

bool load_ffx_runtime(const std::wstring& runtime_path) {
    if (g_ffx_module || !std::filesystem::path(runtime_path).is_absolute()) return false;
    g_ffx_module = load_library_path(runtime_path);
    return g_ffx_module != nullptr;
}

bool load_vulkan_loader() {
    if (g_vk_get_device_proc_addr != nullptr) {
        return true;
    }

    g_vulkan_module = LoadLibraryW(L"vulkan-1.dll");
    if (g_vulkan_module == nullptr) {
        return false;
    }

    g_vk_get_device_proc_addr = reinterpret_cast<PFN_vkGetDeviceProcAddr>(
            GetProcAddress(g_vulkan_module, "vkGetDeviceProcAddr"));
    g_vk_get_instance_proc_addr = reinterpret_cast<PFN_vkGetInstanceProcAddr>(
            GetProcAddress(g_vulkan_module, "vkGetInstanceProcAddr"));
    return g_vk_get_device_proc_addr != nullptr && g_vk_get_instance_proc_addr != nullptr;
}
#else
std::string to_utf8(JNIEnv* env, jstring value) {
    if (value == nullptr) {
        return {};
    }

    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) {
        return {};
    }

    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}

ModuleHandle load_library_path(const std::string& path) {
    return dlopen(path.c_str(), RTLD_NOW | RTLD_LOCAL);
}

void* load_symbol(ModuleHandle module, const char* name) {
    return module == nullptr ? nullptr : dlsym(module, name);
}

void unload_library(ModuleHandle module) {
    if (module != nullptr) {
        dlclose(module);
    }
}

bool load_ffx_runtime(JNIEnv* env, jstring runtime_path_value) {
    const std::string runtime_path = to_utf8(env, runtime_path_value);
    if (g_ffx_module || !std::filesystem::path(runtime_path).is_absolute()) return false;
    g_ffx_module = load_library_path(runtime_path);
    return g_ffx_module != nullptr;
}

bool load_vulkan_loader() {
    if (g_vk_get_device_proc_addr != nullptr) {
        return true;
    }

    g_vulkan_module = dlopen("libvulkan.so.1", RTLD_NOW | RTLD_LOCAL);
    if (g_vulkan_module == nullptr) {
        g_vulkan_module = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    }
    if (g_vulkan_module == nullptr) {
        return false;
    }

    g_vk_get_device_proc_addr = reinterpret_cast<PFN_vkGetDeviceProcAddr>(
            dlsym(g_vulkan_module, "vkGetDeviceProcAddr"));
    g_vk_get_instance_proc_addr = reinterpret_cast<PFN_vkGetInstanceProcAddr>(
            dlsym(g_vulkan_module, "vkGetInstanceProcAddr"));
    return g_vk_get_device_proc_addr != nullptr && g_vk_get_instance_proc_addr != nullptr;
}
#endif

void unload_runtime() {
    unload_library(g_ffx_module);
    unload_library(g_vulkan_module);
    g_ffx_module = nullptr;
    g_vulkan_module = nullptr;
    g_ffx_create_context = nullptr;
    g_ffx_destroy_context = nullptr;
    g_ffx_configure = nullptr;
    g_ffx_query = nullptr;
    g_ffx_dispatch = nullptr;
    g_vk_get_instance_proc_addr = nullptr;
    g_vk_get_device_proc_addr = nullptr;
    g_vk_get_physical_device_surface_support_khr = nullptr;
    g_vk_get_physical_device_queue_family_properties = nullptr;
    g_vk_queue_wait_idle = nullptr;
    g_vk_instance = VK_NULL_HANDLE;
    g_vk_physical_device = VK_NULL_HANDLE;
    g_vk_device = VK_NULL_HANDLE;
    g_vk_graphics_queue = VK_NULL_HANDLE;
    g_vk_graphics_queue_family = 0;
    g_vk_frame_generation_async_compute_queue = VK_NULL_HANDLE;
    g_vk_frame_generation_async_compute_queue_family = 0;
    g_vk_frame_generation_present_queue = VK_NULL_HANDLE;
    g_vk_frame_generation_present_queue_family = 0;
    g_vk_frame_generation_image_acquire_queue = VK_NULL_HANDLE;
    g_vk_frame_generation_image_acquire_queue_family = 0;
    g_frame_generation_queues_available = false;
    g_fsr2_version_id = 0;
    g_fsr3_version_id = 0;
    g_frame_generation_provider_available = false;
    g_frame_generation_swapchain_provider_available = false;
    g_present_statistics = nullptr;
}

struct InitializationGuard {
    ~InitializationGuard() { if (!g_initialized) unload_runtime(); }
};

bool load_ffx_symbols() {
    g_present_statistics = reinterpret_cast<PresentStatistics>(load_symbol(g_ffx_module, "saltsGetPresentStatisticsV1"));
    g_ffx_create_context = reinterpret_cast<PfnFfxCreateContext>(load_symbol(g_ffx_module, "ffxCreateContext"));
    g_ffx_destroy_context = reinterpret_cast<PfnFfxDestroyContext>(load_symbol(g_ffx_module, "ffxDestroyContext"));
    g_ffx_configure = reinterpret_cast<PfnFfxConfigure>(load_symbol(g_ffx_module, "ffxConfigure"));
    g_ffx_query = reinterpret_cast<PfnFfxQuery>(load_symbol(g_ffx_module, "ffxQuery"));
    g_ffx_dispatch = reinterpret_cast<PfnFfxDispatch>(load_symbol(g_ffx_module, "ffxDispatch"));
    return g_ffx_create_context != nullptr
            && g_ffx_destroy_context != nullptr
            && g_ffx_configure != nullptr
            && g_ffx_query != nullptr
            && g_ffx_dispatch != nullptr;
}

template <typename T>
T handle_from_jlong(jlong value) {
    return (T) static_cast<uintptr_t>(value);
}

bool has_vulkan_device_proc(const char* name) {
    return g_vk_get_device_proc_addr != nullptr
            && g_vk_device != VK_NULL_HANDLE
            && g_vk_get_device_proc_addr(g_vk_device, name) != nullptr;
}

bool physical_device_has_extension(const char* name) {
    if (g_vk_get_instance_proc_addr == nullptr
            || g_vk_instance == VK_NULL_HANDLE
            || g_vk_physical_device == VK_NULL_HANDLE) {
        return false;
    }

    auto enumerate_device_extension_properties = reinterpret_cast<PFN_vkEnumerateDeviceExtensionProperties>(
            g_vk_get_instance_proc_addr(g_vk_instance, "vkEnumerateDeviceExtensionProperties"));
    if (enumerate_device_extension_properties == nullptr) {
        return false;
    }

    uint32_t extension_count = 0;
    VkResult result = enumerate_device_extension_properties(g_vk_physical_device, nullptr, &extension_count, nullptr);
    if (result != VK_SUCCESS || extension_count == 0) {
        return false;
    }

    std::vector<VkExtensionProperties> extensions(extension_count);
    result = enumerate_device_extension_properties(g_vk_physical_device, nullptr, &extension_count, extensions.data());
    if (result != VK_SUCCESS) {
        return false;
    }

    return std::any_of(extensions.begin(), extensions.end(), [name](const VkExtensionProperties& extension) {
        return std::strcmp(extension.extensionName, name) == 0;
    });
}

bool has_required_fidelityfx_vulkan_entrypoints() {
    if (!physical_device_has_extension(VK_KHR_DEDICATED_ALLOCATION_EXTENSION_NAME)) {
        return true;
    }

    return has_vulkan_device_proc("vkGetBufferMemoryRequirements2KHR");
}

bool load_vulkan_frame_generation_symbols() {
    if (g_vk_get_instance_proc_addr == nullptr
            || g_vk_get_device_proc_addr == nullptr
            || g_vk_instance == VK_NULL_HANDLE
            || g_vk_device == VK_NULL_HANDLE) {
        return false;
    }

    if (g_vk_get_physical_device_surface_support_khr == nullptr) {
        g_vk_get_physical_device_surface_support_khr = reinterpret_cast<PFN_vkGetPhysicalDeviceSurfaceSupportKHR>(
                g_vk_get_instance_proc_addr(g_vk_instance, "vkGetPhysicalDeviceSurfaceSupportKHR"));
    }
    if (g_vk_get_physical_device_queue_family_properties == nullptr) {
        g_vk_get_physical_device_queue_family_properties =
                reinterpret_cast<PFN_vkGetPhysicalDeviceQueueFamilyProperties>(
                        g_vk_get_instance_proc_addr(g_vk_instance, "vkGetPhysicalDeviceQueueFamilyProperties"));
    }
    return g_vk_get_physical_device_surface_support_khr != nullptr
            && g_vk_get_physical_device_queue_family_properties != nullptr
            && g_vk_queue_wait_idle != nullptr;
}

uint32_t quality_mode(jint quality_preset) {
    switch (quality_preset) {
        case 0:
            return FFX_UPSCALE_QUALITY_MODE_NATIVEAA;
        case 1:
            return FFX_UPSCALE_QUALITY_MODE_QUALITY;
        case 2:
            return FFX_UPSCALE_QUALITY_MODE_BALANCED;
        case 3:
            return FFX_UPSCALE_QUALITY_MODE_PERFORMANCE;
        case 4:
        default:
            return FFX_UPSCALE_QUALITY_MODE_ULTRA_PERFORMANCE;
    }
}

bool query_upscale_versions() {
    uint64_t count = 0;
    ffxQueryDescGetVersions count_query{};
    count_query.header.type = FFX_API_QUERY_DESC_TYPE_GET_VERSIONS;
    count_query.createDescType = FFX_API_CREATE_CONTEXT_DESC_TYPE_UPSCALE;
    count_query.device = g_vk_device;
    count_query.outputCount = &count;
    ffxReturnCode_t result = g_ffx_query(nullptr, &count_query.header);
    if (result != FFX_API_RETURN_OK || count == 0) {
        return false;
    }

    std::vector<uint64_t> ids(count);
    std::vector<const char*> names(count);
    ffxQueryDescGetVersions version_query{};
    version_query.header.type = FFX_API_QUERY_DESC_TYPE_GET_VERSIONS;
    version_query.createDescType = FFX_API_CREATE_CONTEXT_DESC_TYPE_UPSCALE;
    version_query.device = g_vk_device;
    version_query.outputCount = &count;
    version_query.versionIds = ids.data();
    version_query.versionNames = names.data();
    result = g_ffx_query(nullptr, &version_query.header);
    if (result != FFX_API_RETURN_OK || count == 0) {
        return false;
    }

    g_fsr2_version_id = 0;
    g_fsr3_version_id = 0;
    for (uint64_t index = 0; index < count; index++) {
        const char* name = names[index];
        if (name != nullptr && name[0] == '2') {
            g_fsr2_version_id = ids[index];
        } else if (name != nullptr && name[0] == '3') {
            g_fsr3_version_id = ids[index];
        }
    }

    return g_fsr2_version_id != 0 && g_fsr3_version_id != 0;
}

bool query_provider_available(uint64_t create_desc_type) {
    uint64_t count = 0;
    ffxQueryDescGetVersions query{};
    query.header.type = FFX_API_QUERY_DESC_TYPE_GET_VERSIONS;
    query.createDescType = create_desc_type;
    query.device = g_vk_device;
    query.outputCount = &count;
    ffxReturnCode_t result = g_ffx_query(nullptr, &query.header);
    return result == FFX_API_RETURN_OK && count > 0;
}

bool load_graphics_completion() {
    if (!g_vk_get_device_proc_addr || !g_vk_device || !g_vk_graphics_queue) return false;
    g_vk_queue_wait_idle = reinterpret_cast<PFN_vkQueueWaitIdle>(
            g_vk_get_device_proc_addr(g_vk_device, "vkQueueWaitIdle"));
    return g_vk_queue_wait_idle != nullptr;
}

void await_graphics() {
    if (!g_vk_queue_wait_idle || !g_vk_graphics_queue)
        throw DrainFailure("Missing FSR graphics queue completion function");
    VkResult result = g_vk_queue_wait_idle(g_vk_graphics_queue);
    if (result != VK_SUCCESS)
        throw DrainFailure(result == VK_ERROR_DEVICE_LOST ? "FSR Vulkan device lost" : "FSR graphics drain failed");
}

void destroy_upscale_context() {
    if (g_upscale_context != nullptr && g_ffx_destroy_context != nullptr) {
        // FFX immediately frees its descriptors, images and pipelines. The previous
        // frame can still reference them when changing FSR version or resolution.
        // Only drain the queue that recorded the upscale, and only on retirement.
        await_graphics();
        if (g_ffx_destroy_context(&g_upscale_context, nullptr) != FFX_API_RETURN_OK)
            throw DrainFailure("Could not retire FSR upscaling context");
    }
    g_upscale_context = nullptr;
    g_context_fsr_version = 0;
    g_context_max_render_width = 0;
    g_context_max_render_height = 0;
    g_context_max_output_width = 0;
    g_context_max_output_height = 0;
}

ffxReturnCode_t frame_generation_dispatch_callback(ffxDispatchDescFrameGeneration* params, void* user_context) {
    if (params == nullptr || user_context == nullptr || g_ffx_dispatch == nullptr) {
        return FFX_API_RETURN_ERROR_PARAMETER;
    }
    if(present_capture_enabled()) {
        std::lock_guard<std::mutex> lock(g_capture_mutex);
        try {
            g_capture_dispatch_resets[params->frameID] = params->reset;
            while (g_capture_dispatch_resets.size() > 256)
                g_capture_dispatch_resets.erase(g_capture_dispatch_resets.begin());
            capture_generation_inputs(params);
        } catch (...) {
            g_capture_finished = true;
        }
    }
    return g_ffx_dispatch(reinterpret_cast<ffxContext*>(user_context), &params->header);
}

void reset_frame_generation_present_timeline() {
    g_frame_generation_last_configured_frame_id = 0;
    g_frame_generation_pending_frame_id = 0;
    g_frame_generation_last_configured_frame_id_initialized = false;
    g_frame_generation_prepared_for_present = false;
    g_frame_generation_reset_required = true;
}

void unregister_frame_generation_ui_resource() {
    if (g_frame_generation_swapchain_context == nullptr
            || g_frame_generation_swapchain == VK_NULL_HANDLE
            || g_ffx_configure == nullptr) {
        return;
    }

    ffxConfigureDescFrameGenerationSwapChainRegisterUiResourceVK ui_config{};
    ui_config.header.type = FFX_API_CONFIGURE_DESC_TYPE_FGSWAPCHAIN_REGISTERUIRESOURCE_VK;
    ui_config.uiResource = {};
    ui_config.flags = 0;
    g_ffx_configure(&g_frame_generation_swapchain_context, &ui_config.header);
}

void configure_frame_generation_disabled() {
    if (g_frame_generation_context != nullptr && g_ffx_configure != nullptr) {
        ffxConfigureDescFrameGeneration config{};
        config.header.type = FFX_API_CONFIGURE_DESC_TYPE_FRAMEGENERATION;
        config.swapChain = reinterpret_cast<void*>(g_frame_generation_swapchain);
        config.presentCallback = nullptr;
        config.presentCallbackUserContext = nullptr;
        config.frameGenerationCallback = nullptr;
        config.frameGenerationCallbackUserContext = nullptr;
        config.frameGenerationEnabled = false;
        config.allowAsyncWorkloads = false;
        config.HUDLessColor = {};
        config.onlyPresentGenerated = false;
        config.frameID = g_frame_generation_pending_frame_id;
        g_ffx_configure(&g_frame_generation_context, &config.header);
    }

    unregister_frame_generation_ui_resource();
    g_frame_generation_prepared_for_present = false;
    g_frame_generation_reset_required = true;
}

void wait_for_frame_generation_presents() {
    if (g_frame_generation_swapchain == VK_NULL_HANDLE) return;
    if (!g_frame_generation_swapchain_context || !g_ffx_dispatch)
        throw DrainFailure("Cannot synchronize the FSR presenter");

    ffxDispatchDescFrameGenerationSwapChainWaitForPresentsVK wait_desc{};
    wait_desc.header.type = FFX_API_DISPATCH_DESC_TYPE_FGSWAPCHAIN_WAIT_FOR_PRESENTS_VK;
    if (g_ffx_dispatch(&g_frame_generation_swapchain_context, &wait_desc.header) != FFX_API_RETURN_OK)
        throw DrainFailure("FSR presenter drain failed");
}

void drain_frame_generation_work() {
    if (g_frame_generation_context || g_frame_generation_swapchain) await_graphics();
    wait_for_frame_generation_presents();
}

void disable_frame_generation_context() {
    drain_frame_generation_work();
    configure_frame_generation_disabled();
}

void destroy_frame_generation_context() {
    if (g_frame_generation_context != nullptr) {
        disable_frame_generation_context();
        flush_present_capture();
        if (!g_ffx_destroy_context || g_ffx_destroy_context(&g_frame_generation_context, nullptr) != FFX_API_RETURN_OK)
            throw DrainFailure("Cannot retire FSR frame generation context");
    } else {
        unregister_frame_generation_ui_resource();
        g_frame_generation_prepared_for_present = false;
        g_frame_generation_reset_required = true;
    }

    g_frame_generation_context = nullptr;
    g_frame_generation_display_width = 0;
    g_frame_generation_display_height = 0;
    g_frame_generation_backbuffer_format = FFX_API_SURFACE_FORMAT_UNKNOWN;
    g_frame_generation_ready = false;
    reset_frame_generation_present_timeline();
}

void destroy_frame_generation_swapchain_context() {
    destroy_frame_generation_context();
    if (g_frame_generation_swapchain_context != nullptr && g_ffx_destroy_context != nullptr) {
        wait_for_frame_generation_presents();
        if (g_ffx_destroy_context(&g_frame_generation_swapchain_context, nullptr) != FFX_API_RETURN_OK)
            throw DrainFailure("Cannot retire FSR frame generation swapchain context");
    }
    g_frame_generation_swapchain_context = nullptr;
    g_swapchain_replacement_functions = {};
    g_frame_generation_swapchain = VK_NULL_HANDLE;
    g_frame_generation_swapchain_width = 0;
    g_frame_generation_swapchain_height = 0;
    g_frame_generation_swapchain_backbuffer_format = FFX_API_SURFACE_FORMAT_UNKNOWN;
}

ffxReturnCode_t ensure_frame_generation_context(
        uint32_t display_width,
        uint32_t display_height,
        uint32_t backbuffer_format) {
    if (g_frame_generation_context != nullptr
            && g_frame_generation_display_width == display_width
            && g_frame_generation_display_height == display_height
            && g_frame_generation_backbuffer_format == backbuffer_format) {
        return FFX_API_RETURN_OK;
    }

    destroy_frame_generation_context();
    if (!g_frame_generation_provider_available
            || g_frame_generation_swapchain == VK_NULL_HANDLE
            || display_width == 0
            || display_height == 0
            || backbuffer_format == FFX_API_SURFACE_FORMAT_UNKNOWN) {
        return FFX_API_RETURN_NO_PROVIDER;
    }

    ffxCreateBackendVKDesc backend{};
    backend.header.type = FFX_API_CREATE_CONTEXT_DESC_TYPE_BACKEND_VK;
    backend.vkDevice = g_vk_device;
    backend.vkPhysicalDevice = g_vk_physical_device;
    backend.vkDeviceProcAddr = g_vk_get_device_proc_addr;

    ffxCreateContextDescFrameGenerationHudless hudless{};
    hudless.header.type = FFX_API_CREATE_CONTEXT_DESC_TYPE_FRAMEGENERATION_HUDLESS;
    hudless.hudlessBackBufferFormat = FFX_API_SURFACE_FORMAT_R8G8B8A8_UNORM;
    backend.header.pNext = present_capture_enabled() && std::getenv("SALTS_FSR_DIAGNOSTIC_NO_HUDLESS") ? nullptr : &hudless.header;

    ffxCreateContextDescFrameGeneration create_desc{};
    create_desc.header.type = FFX_API_CREATE_CONTEXT_DESC_TYPE_FRAMEGENERATION;
    create_desc.header.pNext = &backend.header;
    // Frame generation consumes the same finite reverse-Z depth as the FSR3 upscaler.
    create_desc.flags = FFX_FRAMEGENERATION_ENABLE_DEPTH_INVERTED;
    create_desc.displaySize = {display_width, display_height};
    create_desc.maxRenderSize = {display_width, display_height};
    create_desc.backBufferFormat = backbuffer_format;

    ffxReturnCode_t result = g_ffx_create_context(&g_frame_generation_context, &create_desc.header, nullptr);
    if (result != FFX_API_RETURN_OK) {
        destroy_frame_generation_context();
        return result;
    }

    ffxConfigureDescFrameGeneration config{};
    config.header.type = FFX_API_CONFIGURE_DESC_TYPE_FRAMEGENERATION;
    config.swapChain = reinterpret_cast<void*>(g_frame_generation_swapchain);
    config.frameGenerationCallback = frame_generation_dispatch_callback;
    config.frameGenerationCallbackUserContext = &g_frame_generation_context;
    config.frameGenerationEnabled = false;
    config.allowAsyncWorkloads = false;
    config.frameID = 0;
    result = g_ffx_configure(&g_frame_generation_context, &config.header);
    if (result != FFX_API_RETURN_OK) {
        destroy_frame_generation_context();
        return result;
    }

    g_frame_generation_display_width = display_width;
    g_frame_generation_display_height = display_height;
    g_frame_generation_backbuffer_format = backbuffer_format;
    g_frame_generation_ready = true;
    return FFX_API_RETURN_OK;
}

VkQueueInfoFFXAPI queue_info(VkQueue queue, uint32_t family) {
    VkQueueInfoFFXAPI result{};
    result.queue = queue;
    result.familyIndex = family;
    result.submitFunc = nullptr;
    return result;
}

bool queue_supports_present(uint32_t family, VkSurfaceKHR surface) {
    if (g_vk_get_physical_device_surface_support_khr == nullptr || surface == VK_NULL_HANDLE) {
        return false;
    }

    VkBool32 supported = VK_FALSE;
    VkResult result = g_vk_get_physical_device_surface_support_khr(g_vk_physical_device, family, surface, &supported);
    return result == VK_SUCCESS && supported == VK_TRUE;
}

bool queue_family_supports(uint32_t family, VkQueueFlags required_flags) {
    if (g_vk_get_physical_device_queue_family_properties == nullptr
            || g_vk_physical_device == VK_NULL_HANDLE) {
        return false;
    }

    uint32_t family_count = 0;
    g_vk_get_physical_device_queue_family_properties(g_vk_physical_device, &family_count, nullptr);
    if (family >= family_count || family_count == 0) {
        return false;
    }

    std::vector<VkQueueFamilyProperties> properties(family_count);
    g_vk_get_physical_device_queue_family_properties(g_vk_physical_device, &family_count, properties.data());
    if (family >= family_count || properties[family].queueCount == 0) {
        return false;
    }

    VkQueueFlags available_flags = properties[family].queueFlags;
    if ((required_flags & VK_QUEUE_TRANSFER_BIT) != 0
            && (available_flags & (VK_QUEUE_TRANSFER_BIT | VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT)) != 0) {
        required_flags &= ~VK_QUEUE_TRANSFER_BIT;
    }
    return (available_flags & required_flags) == required_flags;
}

bool validate_frame_generation_queues() {
    if (!load_vulkan_frame_generation_symbols()
            || g_vk_graphics_queue == VK_NULL_HANDLE
            || g_vk_frame_generation_async_compute_queue == VK_NULL_HANDLE
            || g_vk_frame_generation_present_queue == VK_NULL_HANDLE
            || g_vk_frame_generation_image_acquire_queue == VK_NULL_HANDLE) {
        return false;
    }

    const VkQueue queues[] = {
            g_vk_graphics_queue,
            g_vk_frame_generation_async_compute_queue,
            g_vk_frame_generation_present_queue,
            g_vk_frame_generation_image_acquire_queue
    };
    for (size_t left = 0; left < std::size(queues); left++) {
        for (size_t right = left + 1; right < std::size(queues); right++) {
            if (queues[left] == queues[right]) {
                return false;
            }
        }
    }

    return queue_family_supports(
                   g_vk_graphics_queue_family,
                   VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT)
            && queue_family_supports(g_vk_frame_generation_async_compute_queue_family, VK_QUEUE_COMPUTE_BIT)
            && queue_family_supports(g_vk_frame_generation_present_queue_family, VK_QUEUE_TRANSFER_BIT)
            && queue_family_supports(g_vk_frame_generation_image_acquire_queue_family, 0);
}

void complete_initialization(bool has_frame_generation_families) {
    // Keep InitializationGuard responsible for rollback until every fallible
    // probe has completed, including queue-property vector allocation.
    const bool provider = query_provider_available(FFX_API_CREATE_CONTEXT_DESC_TYPE_FRAMEGENERATION);
    const bool swapchain = g_present_statistics &&
            query_provider_available(FFX_API_CREATE_CONTEXT_DESC_TYPE_FGSWAPCHAIN_VK);
    const bool queues = has_frame_generation_families && validate_frame_generation_queues();
    g_frame_generation_provider_available = provider;
    g_frame_generation_swapchain_provider_available = swapchain;
    g_frame_generation_queues_available = queues;
    g_frame_generation_ready = false;
    g_upscaling_supported = true;
    g_initialized = true;
}

uint64_t version_id_for(int fsr_version) {
    return fsr_version == 2 ? g_fsr2_version_id : g_fsr3_version_id;
}

ffxReturnCode_t ensure_upscale_context(
        int fsr_version,
        uint32_t render_width,
        uint32_t render_height,
        uint32_t output_width,
        uint32_t output_height) {
    if (g_upscale_context != nullptr
            && g_context_fsr_version == fsr_version
            && render_width == g_context_max_render_width
            && render_height == g_context_max_render_height
            && output_width == g_context_max_output_width
            && output_height == g_context_max_output_height) {
        return FFX_API_RETURN_OK;
    }

    destroy_upscale_context();

    uint64_t version_id = version_id_for(fsr_version);
    if (version_id == 0) {
        return FFX_API_RETURN_NO_PROVIDER;
    }

    ffxCreateBackendVKDesc backend{};
    backend.header.type = FFX_API_CREATE_CONTEXT_DESC_TYPE_BACKEND_VK;
    backend.vkDevice = g_vk_device;
    backend.vkPhysicalDevice = g_vk_physical_device;
    backend.vkDeviceProcAddr = g_vk_get_device_proc_addr;

    ffxOverrideVersion version_override{};
    version_override.header.type = FFX_API_DESC_TYPE_OVERRIDE_VERSION;
    version_override.versionId = version_id;
    backend.header.pNext = &version_override.header;

    ffxCreateContextDescUpscale create_desc{};
    create_desc.header.type = FFX_API_CREATE_CONTEXT_DESC_TYPE_UPSCALE;
    create_desc.header.pNext = &backend.header;
    // Java converts Minecraft's display-encoded scene to linear LDR before dispatch.
    create_desc.flags = FFX_UPSCALE_ENABLE_DEPTH_INVERTED | FFX_UPSCALE_ENABLE_AUTO_EXPOSURE;
    create_desc.maxRenderSize = {render_width, render_height};
    create_desc.maxUpscaleSize = {output_width, output_height};

    ffxReturnCode_t result = g_ffx_create_context(&g_upscale_context, &create_desc.header, nullptr);
    if (result != FFX_API_RETURN_OK) {
        destroy_upscale_context();
        return result;
    }

    g_context_fsr_version = fsr_version;
    g_context_max_render_width = render_width;
    g_context_max_render_height = render_height;
    g_context_max_output_width = output_width;
    g_context_max_output_height = output_height;
    return FFX_API_RETURN_OK;
}

VkResult create_frame_generation_swapchain(
        VkDevice device,
        const VkSwapchainCreateInfoKHR* create_info,
        const VkAllocationCallbacks* allocator,
        VkSwapchainKHR* out_swapchain) {
    if (!g_initialized
            || !g_frame_generation_provider_available
            || !g_frame_generation_swapchain_provider_available
            || !g_frame_generation_queues_available
            || create_info == nullptr
            || out_swapchain == nullptr
            || device != g_vk_device) {
        std::fprintf(stderr, "Salt's FSR: swapchain prerequisites unavailable (initialized=%d provider=%d swapchainProvider=%d queues=%d deviceMatch=%d)\n",
                g_initialized, g_frame_generation_provider_available, g_frame_generation_swapchain_provider_available,
                g_frame_generation_queues_available, device == g_vk_device);
        return VK_ERROR_FEATURE_NOT_PRESENT;
    }

    uint32_t backbuffer_format = ffxApiGetSurfaceFormatVK(create_info->imageFormat);
    if (backbuffer_format == FFX_API_SURFACE_FORMAT_UNKNOWN) {
        return VK_ERROR_FORMAT_NOT_SUPPORTED;
    }
    if (!queue_supports_present(g_vk_frame_generation_present_queue_family, create_info->surface)) {
        std::fprintf(stderr, "Salt's FSR: private queue family cannot present to this surface\n");
        return VK_ERROR_FEATURE_NOT_PRESENT;
    }
    if (g_frame_generation_swapchain != VK_NULL_HANDLE) {
        std::fprintf(stderr, "Salt's FSR: previous frame-generation swapchain is still alive\n");
        return VK_ERROR_INITIALIZATION_FAILED;
    }

    // Publish a proxy only after both native contexts and all required entry points exist.
    *out_swapchain = VK_NULL_HANDLE;

    if (g_frame_generation_swapchain_context == nullptr) {
        // The SDK consumes/destroys its input oldSwapchain. RenderPearl owns that lifetime,
        // including fallback after initialization failure, so never transfer the old handle.
        VkSwapchainKHR swapchain = VK_NULL_HANDLE;
        ffxCreateContextDescFrameGenerationSwapChainVK create_desc{};
        create_desc.header.type = FFX_API_CREATE_CONTEXT_DESC_TYPE_FGSWAPCHAIN_VK;
        create_desc.physicalDevice = g_vk_physical_device;
        create_desc.device = g_vk_device;
        create_desc.swapchain = &swapchain;
        create_desc.allocator = const_cast<VkAllocationCallbacks*>(allocator);
        create_desc.createInfo = *create_info;
        create_desc.createInfo.oldSwapchain = VK_NULL_HANDLE;
        create_desc.gameQueue = queue_info(g_vk_graphics_queue, g_vk_graphics_queue_family);
        create_desc.asyncComputeQueue = queue_info(
                g_vk_frame_generation_async_compute_queue,
                g_vk_frame_generation_async_compute_queue_family);
        create_desc.presentQueue = queue_info(
                g_vk_frame_generation_present_queue,
                g_vk_frame_generation_present_queue_family);
        create_desc.imageAcquireQueue = queue_info(
                g_vk_frame_generation_image_acquire_queue,
                g_vk_frame_generation_image_acquire_queue_family);

        ffxReturnCode_t result = g_ffx_create_context(&g_frame_generation_swapchain_context, &create_desc.header, nullptr);
        if (result != FFX_API_RETURN_OK) {
            std::fprintf(stderr, "Salt's FSR: swapchain context creation failed with FidelityFX code %u\n", static_cast<unsigned>(result));
            destroy_frame_generation_swapchain_context();
            return VK_ERROR_FEATURE_NOT_PRESENT;
        }

        g_frame_generation_swapchain = swapchain;

        ffxQueryDescSwapchainReplacementFunctionsVK replacement_query{};
        replacement_query.header.type = FFX_API_QUERY_DESC_TYPE_FGSWAPCHAIN_FUNCTIONS_VK;
        result = g_ffx_query(&g_frame_generation_swapchain_context, &replacement_query.header);
        if (result != FFX_API_RETURN_OK
                || replacement_query.pOutCreateSwapchainFFXAPI == nullptr
                || replacement_query.pOutDestroySwapchainFFXAPI == nullptr
                || replacement_query.pOutGetSwapchainImagesKHR == nullptr
                || replacement_query.pOutAcquireNextImageKHR == nullptr
                || replacement_query.pOutQueuePresentKHR == nullptr
                || replacement_query.pOutGetLastPresentCountFFXAPI == nullptr) {
            std::fprintf(stderr, "Salt's FSR: swapchain replacement query failed with FidelityFX code %u\n", static_cast<unsigned>(result));
            destroy_frame_generation_swapchain_context();
            return VK_ERROR_FEATURE_NOT_PRESENT;
        }
        g_swapchain_replacement_functions = replacement_query;
    } else {
        if (g_swapchain_replacement_functions.pOutCreateSwapchainFFXAPI == nullptr) {
            return VK_ERROR_FEATURE_NOT_PRESENT;
        }
        VkSwapchainKHR swapchain = VK_NULL_HANDLE;
        VkSwapchainCreateInfoKHR independent_create_info = *create_info;
        independent_create_info.oldSwapchain = VK_NULL_HANDLE;
        VkResult result = g_swapchain_replacement_functions.pOutCreateSwapchainFFXAPI(
                device,
                &independent_create_info,
                allocator,
                &swapchain,
                g_frame_generation_swapchain_context);
        if (result != VK_SUCCESS) {
            return result;
        }
        g_frame_generation_swapchain = swapchain;
    }

    g_frame_generation_swapchain_width = std::max(1u, create_info->imageExtent.width);
    g_frame_generation_swapchain_height = std::max(1u, create_info->imageExtent.height);
    g_frame_generation_swapchain_backbuffer_format = backbuffer_format;
    reset_frame_generation_present_timeline();

    ffxReturnCode_t framegen_result = ensure_frame_generation_context(
            g_frame_generation_swapchain_width,
            g_frame_generation_swapchain_height,
            backbuffer_format);
    if (framegen_result != FFX_API_RETURN_OK) {
        std::fprintf(stderr, "Salt's FSR: frame-generation context creation failed with FidelityFX code %u\n", static_cast<unsigned>(framegen_result));
        destroy_frame_generation_swapchain_context();
        return VK_ERROR_FEATURE_NOT_PRESENT;
    }

    *out_swapchain = g_frame_generation_swapchain;
    return VK_SUCCESS;
}

bool owns_frame_generation_swapchain(VkSwapchainKHR swapchain) {
    return g_frame_generation_swapchain_context != nullptr
            && swapchain != VK_NULL_HANDLE
            && swapchain == g_frame_generation_swapchain;
}

FfxApiResource resource(
        jlong image,
        uint32_t format,
        uint32_t width,
        uint32_t height,
        uint32_t usage,
        uint32_t state) {
    FfxApiResource result{};
    if (image == 0 || width == 0 || height == 0) {
        return result;
    }

    result.resource = reinterpret_cast<void*>(static_cast<uintptr_t>(image));
    result.description.type = FFX_API_RESOURCE_TYPE_TEXTURE2D;
    result.description.format = format;
    result.description.width = width;
    result.description.height = height;
    result.description.depth = 1;
    result.description.mipCount = 1;
    result.description.flags = FFX_API_RESOURCE_FLAGS_NONE;
    result.description.usage = usage;
    result.state = state;
    return result;
}

FfxApiResource color_input(jlong image, uint32_t width, uint32_t height) {
    return resource(
            image,
            FFX_API_SURFACE_FORMAT_R16G16B16A16_FLOAT,
            width,
            height,
            FFX_API_RESOURCE_USAGE_READ_ONLY,
            FFX_API_RESOURCE_STATE_PIXEL_COMPUTE_READ);
}

FfxApiResource output_color(jlong image, uint32_t width, uint32_t height) {
    return resource(
            image,
            FFX_API_SURFACE_FORMAT_R16G16B16A16_FLOAT,
            width,
            height,
            FFX_API_RESOURCE_USAGE_UAV | FFX_API_RESOURCE_USAGE_RENDERTARGET,
            FFX_API_RESOURCE_STATE_UNORDERED_ACCESS);
}

FfxApiResource hudless_color(jlong image, uint32_t width, uint32_t height) {
    return resource(
            image,
            FFX_API_SURFACE_FORMAT_R8G8B8A8_UNORM,
            width,
            height,
            FFX_API_RESOURCE_USAGE_READ_ONLY,
            FFX_API_RESOURCE_STATE_GENERIC_READ);
}

FfxApiResource depth_input(jlong image, uint32_t width, uint32_t height) {
    return resource(
            image,
            FFX_API_SURFACE_FORMAT_R32_FLOAT,
            width,
            height,
            FFX_API_RESOURCE_USAGE_DEPTHTARGET,
            FFX_API_RESOURCE_STATE_COMPUTE_READ);
}

FfxApiResource motion_input(jlong image, uint32_t width, uint32_t height) {
    return resource(
            image,
            FFX_API_SURFACE_FORMAT_R16G16_FLOAT,
            width,
            height,
            FFX_API_RESOURCE_USAGE_READ_ONLY,
            FFX_API_RESOURCE_STATE_PIXEL_COMPUTE_READ);
}

FfxApiResource mask_input(jlong image, uint32_t width, uint32_t height) {
    return resource(
            image,
            FFX_API_SURFACE_FORMAT_R8_UNORM,
            width,
            height,
            FFX_API_RESOURCE_USAGE_READ_ONLY,
            FFX_API_RESOURCE_STATE_PIXEL_COMPUTE_READ);
}

#endif
}

extern "C" JNIEXPORT jint JNICALL
Java_org_betterLostItems_salts_1anti_1aliasing_client_render_vulkan_fsr_FsrNativeBridge_initializeNative(
        JNIEnv* env,
        jclass,
        jstring runtime_path,
        jlong vk_instance,
        jlong vk_physical_device,
        jlong vk_device,
        jlong vk_graphics_queue,
        jint graphics_queue_family,
        jlong vk_async_compute_queue,
        jint async_compute_queue_family,
        jlong vk_present_queue,
        jint present_queue_family,
        jlong vk_image_acquire_queue,
        jint image_acquire_queue_family) {
    return guarded<jint>(env, [&]() -> jint {
        std::lock_guard<std::mutex> lock(g_mutex);

#if !defined(SALTS_FSR_WITH_FFX_SDK)
        (void) env;
        (void) runtime_path;
        (void) vk_instance;
        (void) vk_physical_device;
        (void) vk_device;
        (void) vk_graphics_queue;
        (void) graphics_queue_family;
        (void) vk_async_compute_queue;
        (void) async_compute_queue_family;
        (void) vk_present_queue;
        (void) present_queue_family;
        (void) vk_image_acquire_queue;
        (void) image_acquire_queue_family;
        g_initialized = false;
        g_upscaling_supported = false;
        g_frame_generation_ready = false;
        return -100;
#else
        if (g_initialized) return -6;
        InitializationGuard rollback;
        if (vk_instance == 0
                || vk_physical_device == 0
                || vk_device == 0
                || vk_graphics_queue == 0
                || graphics_queue_family < 0) {
            return -1;
        }

#if defined(_WIN32)
        if (!load_ffx_runtime(to_wstring(env, runtime_path))) {
            return -2;
        }
#else
        if (!load_ffx_runtime(env, runtime_path)) {
            return -2;
        }
#endif
        if (!load_ffx_symbols()) {
            return -3;
        }
        if (!load_vulkan_loader()) {
            return -4;
        }

        g_vk_instance = handle_from_jlong<VkInstance>(vk_instance);
        g_vk_physical_device = handle_from_jlong<VkPhysicalDevice>(vk_physical_device);
        g_vk_device = handle_from_jlong<VkDevice>(vk_device);
        g_vk_graphics_queue = handle_from_jlong<VkQueue>(vk_graphics_queue);
        g_vk_graphics_queue_family = static_cast<uint32_t>(graphics_queue_family);
        g_vk_frame_generation_async_compute_queue = handle_from_jlong<VkQueue>(vk_async_compute_queue);
        g_vk_frame_generation_async_compute_queue_family = async_compute_queue_family < 0
                ? 0u
                : static_cast<uint32_t>(async_compute_queue_family);
        g_vk_frame_generation_present_queue = handle_from_jlong<VkQueue>(vk_present_queue);
        g_vk_frame_generation_present_queue_family = present_queue_family < 0
                ? 0u
                : static_cast<uint32_t>(present_queue_family);
        g_vk_frame_generation_image_acquire_queue = handle_from_jlong<VkQueue>(vk_image_acquire_queue);
        g_vk_frame_generation_image_acquire_queue_family = image_acquire_queue_family < 0
                ? 0u
                : static_cast<uint32_t>(image_acquire_queue_family);

        // Ordinary upscaling needs this even on a device with no spare queues.
        if (!load_graphics_completion() || !has_required_fidelityfx_vulkan_entrypoints()) {
            return -7;
        }

        if (!query_upscale_versions()) {
            g_initialized = false;
            g_upscaling_supported = false;
            g_frame_generation_ready = false;
            return -5;
        }

        complete_initialization(async_compute_queue_family >= 0
                && present_queue_family >= 0 && image_acquire_queue_family >= 0);
        return 0;
#endif
    });
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_betterLostItems_salts_1anti_1aliasing_client_render_vulkan_fsr_FsrNativeBridge_isUpscalingSupportedNative(
        JNIEnv* env,
        jclass) {
    return guarded<jboolean>(env, [&]() -> jboolean {
        std::lock_guard<std::mutex> lock(g_mutex);
        return g_initialized && g_upscaling_supported ? JNI_TRUE : JNI_FALSE;
    });
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_betterLostItems_salts_1anti_1aliasing_client_render_vulkan_fsr_FsrNativeBridge_isFrameGenerationSupportedNative(
        JNIEnv* env,
        jclass) {
    return guarded<jboolean>(env, [&]() -> jboolean {
        std::lock_guard<std::mutex> lock(g_mutex);
#if !defined(SALTS_FSR_WITH_FFX_SDK)
        return JNI_FALSE;
#else
        return g_initialized
                && g_frame_generation_provider_available
                && g_frame_generation_swapchain_provider_available
                && g_frame_generation_queues_available
                ? JNI_TRUE
                : JNI_FALSE;
#endif
    });
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_betterLostItems_salts_1anti_1aliasing_client_render_vulkan_fsr_FsrNativeBridge_isFrameGenerationSwapchainActiveNative(
        JNIEnv* env,
        jclass) {
    return guarded<jboolean>(env, [&]() -> jboolean {
        std::lock_guard<std::mutex> lock(g_mutex);
        return g_initialized && g_frame_generation_ready ? JNI_TRUE : JNI_FALSE;
    });
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_betterLostItems_salts_1anti_1aliasing_client_render_vulkan_fsr_FsrNativeBridge_isFrameGenerationSwapchainOwnedNative(
        JNIEnv* env,
        jclass) {
    return guarded<jboolean>(env, [&]() -> jboolean {
        std::lock_guard<std::mutex> lock(g_mutex);
#if !defined(SALTS_FSR_WITH_FFX_SDK)
        return JNI_FALSE;
#else
        return g_initialized
                && g_frame_generation_swapchain_context != nullptr
                && g_frame_generation_swapchain != VK_NULL_HANDLE
                ? JNI_TRUE
                : JNI_FALSE;
#endif
    });
}

extern "C" JNIEXPORT void JNICALL
Java_org_betterLostItems_salts_1anti_1aliasing_client_render_vulkan_fsr_FsrNativeBridge_waitForPresentsNative(
        JNIEnv* env, jclass) {
    return guarded<void>(env, [&]() -> void {
        std::lock_guard<std::mutex> lock(g_mutex);
#if defined(SALTS_FSR_WITH_FFX_SDK)
        // vkDeviceWaitIdle requires external synchronization of every device queue,
        // including the replacement swapchain's background presentation queue.
        drain_frame_generation_work();
#endif
    });
}

extern "C" JNIEXPORT void JNICALL
Java_org_betterLostItems_salts_1anti_1aliasing_client_render_vulkan_fsr_FsrNativeBridge_disableFrameGenerationNative(
        JNIEnv* env,
        jclass) {
    return guarded<void>(env, [&]() -> void {
        std::lock_guard<std::mutex> lock(g_mutex);
#if defined(SALTS_FSR_WITH_FFX_SDK)
        destroy_frame_generation_context();
#endif
        g_frame_generation_ready = false;
    });
}

extern "C" JNIEXPORT void JNICALL
Java_org_betterLostItems_salts_1anti_1aliasing_client_render_vulkan_fsr_FsrNativeBridge_discardPreparedFrameNative(JNIEnv* env, jclass) {
    return guarded<void>(env, [&]() -> void {
        std::lock_guard<std::mutex> lock(g_mutex);
#if defined(SALTS_FSR_WITH_FFX_SDK)
        g_frame_generation_prepared_for_present = false;
        g_frame_generation_reset_required = true;
#endif
    });
}

extern "C" JNIEXPORT void JNICALL
Java_org_betterLostItems_salts_1anti_1aliasing_client_render_vulkan_fsr_FsrNativeBridge_flushDiagnosticCaptureNative(JNIEnv* env,jclass) {
    return guarded<void>(env, [&]() -> void {
        std::lock_guard<std::mutex> lock(g_mutex);
#if defined(SALTS_FSR_WITH_FFX_SDK)
        if(present_capture_enabled()) { wait_for_frame_generation_presents(); flush_present_capture(); }
#endif
    });
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_betterLostItems_salts_1anti_1aliasing_client_render_vulkan_fsr_FsrNativeBridge_readPresentStatisticsNative(
        JNIEnv* env, jclass, jlongArray out) {
    return guarded<jboolean>(env, [&]() -> jboolean {
        std::lock_guard<std::mutex> lock(g_mutex);
#if !defined(SALTS_FSR_WITH_FFX_SDK)
        return JNI_FALSE;
#else
        if (!g_initialized || !g_frame_generation_swapchain || !g_present_statistics ||
            !out || env->GetArrayLength(out) != 3) return JNI_FALSE;
        uint64_t counts[3]{};
        g_present_statistics(g_frame_generation_swapchain, counts);
        jlong values[]{static_cast<jlong>(counts[0]), static_cast<jlong>(counts[1]), static_cast<jlong>(counts[2])};
        env->SetLongArrayRegion(out, 0, 3, values);
        return JNI_TRUE;
#endif
    });
}

extern "C" JNIEXPORT jint JNICALL
Java_org_betterLostItems_salts_1anti_1aliasing_client_render_vulkan_fsr_FsrNativeBridge_createFrameGenerationSwapchainNative(
        JNIEnv* env,
        jclass,
        jlong vk_device,
        jlong create_info_address,
        jlong allocator_address,
        jlong out_swapchain_address) {
    return guarded<jint>(env, [&]() -> jint {
        std::lock_guard<std::mutex> lock(g_mutex);

#if !defined(SALTS_FSR_WITH_FFX_SDK)
        (void) vk_device;
        (void) create_info_address;
        (void) allocator_address;
        (void) out_swapchain_address;
        return std::numeric_limits<jint>::min();
#else
        if (!g_initialized
                || create_info_address == 0
                || out_swapchain_address == 0
                || vk_device == 0) {
            return std::numeric_limits<jint>::min();
        }

        VkResult result = create_frame_generation_swapchain(
                handle_from_jlong<VkDevice>(vk_device),
                reinterpret_cast<const VkSwapchainCreateInfoKHR*>(static_cast<uintptr_t>(create_info_address)),
                reinterpret_cast<const VkAllocationCallbacks*>(static_cast<uintptr_t>(allocator_address)),
                reinterpret_cast<VkSwapchainKHR*>(static_cast<uintptr_t>(out_swapchain_address)));
        return result == VK_ERROR_FEATURE_NOT_PRESENT ? std::numeric_limits<jint>::min() : static_cast<jint>(result);
#endif
    });
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_betterLostItems_salts_1anti_1aliasing_client_render_vulkan_fsr_FsrNativeBridge_destroyFrameGenerationSwapchainNative(
        JNIEnv* env,
        jclass,
        jlong vk_device,
        jlong swapchain,
        jlong allocator_address) {
    return guarded<jboolean>(env, [&]() -> jboolean {
        std::lock_guard<std::mutex> lock(g_mutex);

#if !defined(SALTS_FSR_WITH_FFX_SDK)
        (void) vk_device;
        (void) swapchain;
        (void) allocator_address;
        return JNI_FALSE;
#else
        VkSwapchainKHR vk_swapchain = handle_from_jlong<VkSwapchainKHR>(swapchain);
        if (handle_from_jlong<VkDevice>(vk_device) != g_vk_device
                || !owns_frame_generation_swapchain(vk_swapchain)
                || g_swapchain_replacement_functions.pOutDestroySwapchainFFXAPI == nullptr) {
            return JNI_FALSE;
        }

        destroy_frame_generation_context();
        wait_for_frame_generation_presents();
        g_swapchain_replacement_functions.pOutDestroySwapchainFFXAPI(
                handle_from_jlong<VkDevice>(vk_device),
                vk_swapchain,
                reinterpret_cast<const VkAllocationCallbacks*>(static_cast<uintptr_t>(allocator_address)),
                g_frame_generation_swapchain_context);
        g_frame_generation_swapchain = VK_NULL_HANDLE;
        g_frame_generation_swapchain_width = 0;
        g_frame_generation_swapchain_height = 0;
        g_frame_generation_swapchain_backbuffer_format = FFX_API_SURFACE_FORMAT_UNKNOWN;
        reset_frame_generation_present_timeline();
        return JNI_TRUE;
#endif
    });
}

extern "C" JNIEXPORT jint JNICALL
Java_org_betterLostItems_salts_1anti_1aliasing_client_render_vulkan_fsr_FsrNativeBridge_getFrameGenerationSwapchainImagesNative(
        JNIEnv* env,
        jclass,
        jlong vk_device,
        jlong swapchain,
        jlong image_count_address,
        jlong images_address) {
    return guarded<jint>(env, [&]() -> jint {
        std::lock_guard<std::mutex> lock(g_mutex);

#if !defined(SALTS_FSR_WITH_FFX_SDK)
        (void) vk_device;
        (void) swapchain;
        (void) image_count_address;
        (void) images_address;
        return std::numeric_limits<jint>::min();
#else
        VkSwapchainKHR vk_swapchain = handle_from_jlong<VkSwapchainKHR>(swapchain);
        if (!owns_frame_generation_swapchain(vk_swapchain)
                || image_count_address == 0
                || g_swapchain_replacement_functions.pOutGetSwapchainImagesKHR == nullptr) {
            return std::numeric_limits<jint>::min();
        }

        return static_cast<jint>(g_swapchain_replacement_functions.pOutGetSwapchainImagesKHR(
                handle_from_jlong<VkDevice>(vk_device),
                vk_swapchain,
                reinterpret_cast<uint32_t*>(static_cast<uintptr_t>(image_count_address)),
                reinterpret_cast<VkImage*>(static_cast<uintptr_t>(images_address))));
#endif
    });
}

extern "C" JNIEXPORT jint JNICALL
Java_org_betterLostItems_salts_1anti_1aliasing_client_render_vulkan_fsr_FsrNativeBridge_acquireNextFrameGenerationImageNative(
        JNIEnv* env,
        jclass,
        jlong vk_device,
        jlong swapchain,
        jlong timeout,
        jlong semaphore,
        jlong fence,
        jlong image_index_address) {
    return guarded<jint>(env, [&]() -> jint {
        std::lock_guard<std::mutex> lock(g_mutex);

#if !defined(SALTS_FSR_WITH_FFX_SDK)
        (void) vk_device;
        (void) swapchain;
        (void) timeout;
        (void) semaphore;
        (void) fence;
        (void) image_index_address;
        return std::numeric_limits<jint>::min();
#else
        VkSwapchainKHR vk_swapchain = handle_from_jlong<VkSwapchainKHR>(swapchain);
        if (!owns_frame_generation_swapchain(vk_swapchain)
                || image_index_address == 0
                || g_swapchain_replacement_functions.pOutAcquireNextImageKHR == nullptr) {
            return std::numeric_limits<jint>::min();
        }

        return static_cast<jint>(g_swapchain_replacement_functions.pOutAcquireNextImageKHR(
                handle_from_jlong<VkDevice>(vk_device),
                vk_swapchain,
                static_cast<uint64_t>(timeout),
                handle_from_jlong<VkSemaphore>(semaphore),
                handle_from_jlong<VkFence>(fence),
                reinterpret_cast<uint32_t*>(static_cast<uintptr_t>(image_index_address))));
#endif
    });
}

extern "C" JNIEXPORT jint JNICALL
Java_org_betterLostItems_salts_1anti_1aliasing_client_render_vulkan_fsr_FsrNativeBridge_presentFrameGenerationSwapchainNative(
        JNIEnv* env,
        jclass,
        jlong vk_queue,
        jlong present_info_address) {
    return guarded<jint>(env, [&]() -> jint {
        std::lock_guard<std::mutex> lock(g_mutex);

#if !defined(SALTS_FSR_WITH_FFX_SDK)
        (void) vk_queue;
        (void) present_info_address;
        return std::numeric_limits<jint>::min();
#else
        if (present_info_address == 0 || g_swapchain_replacement_functions.pOutQueuePresentKHR == nullptr) {
            return std::numeric_limits<jint>::min();
        }

        const VkPresentInfoKHR* present_info =
                reinterpret_cast<const VkPresentInfoKHR*>(static_cast<uintptr_t>(present_info_address));
        if (present_info->swapchainCount != 1
                || present_info->pSwapchains == nullptr
                || !owns_frame_generation_swapchain(present_info->pSwapchains[0])) {
            return std::numeric_limits<jint>::min();
        }

        VkQueue queue = handle_from_jlong<VkQueue>(vk_queue);
        if (queue == VK_NULL_HANDLE || queue != g_vk_graphics_queue) {
            return static_cast<jint>(VK_ERROR_INITIALIZATION_FAILED);
        }

        const bool prepared_for_present = g_frame_generation_ready
                && g_frame_generation_context != nullptr
                && g_frame_generation_prepared_for_present;
        if (!prepared_for_present && g_frame_generation_context != nullptr) {
            // A present may still happen when rendering was skipped (menus, resize, or an
            // evaluation failure). Disable interpolation so the proxy never reuses stale data.
            configure_frame_generation_disabled();
        }

        VkResult result = g_swapchain_replacement_functions.pOutQueuePresentKHR(queue, present_info);
        const bool presented = result == VK_SUCCESS || result == VK_SUBOPTIMAL_KHR;
        if (presented && prepared_for_present) {
            g_frame_generation_reset_required = false;
        } else {
            g_frame_generation_reset_required = true;
        }
        g_frame_generation_prepared_for_present = false;
        return static_cast<jint>(result);
#endif
    });
}

extern "C" JNIEXPORT jint JNICALL
Java_org_betterLostItems_salts_1anti_1aliasing_client_render_vulkan_fsr_FsrNativeBridge_queryOptimalSettingsNative(
        JNIEnv* env,
        jclass,
        jint quality_preset,
        jint output_width,
        jint output_height,
        jintArray out_render_size) {
    return guarded<jint>(env, [&]() -> jint {
        std::lock_guard<std::mutex> lock(g_mutex);
        if (!g_initialized || !g_upscaling_supported || output_width <= 0 || output_height <= 0) {
            return -1;
        }

#if !defined(SALTS_FSR_WITH_FFX_SDK)
        (void) env;
        (void) quality_preset;
        (void) out_render_size;
        return -100;
#else
        uint32_t render_width = 0;
        uint32_t render_height = 0;
        ffxQueryDescUpscaleGetRenderResolutionFromQualityMode query{};
        query.header.type = FFX_API_QUERY_DESC_TYPE_UPSCALE_GETRENDERRESOLUTIONFROMQUALITYMODE;
        query.displayWidth = static_cast<uint32_t>(output_width);
        query.displayHeight = static_cast<uint32_t>(output_height);
        query.qualityMode = quality_mode(quality_preset);
        query.pOutRenderWidth = &render_width;
        query.pOutRenderHeight = &render_height;
        ffxReturnCode_t result = g_ffx_query(nullptr, &query.header);
        if (result != FFX_API_RETURN_OK) {
            return static_cast<jint>(result);
        }

        int32_t jitter_phase_count = 0;
        ffxQueryDescUpscaleGetJitterPhaseCount jitter_query{};
        jitter_query.header.type = FFX_API_QUERY_DESC_TYPE_UPSCALE_GETJITTERPHASECOUNT;
        jitter_query.renderWidth = render_width;
        jitter_query.displayWidth = static_cast<uint32_t>(output_width);
        jitter_query.pOutPhaseCount = &jitter_phase_count;
        result = g_ffx_query(nullptr, &jitter_query.header);
        if (result != FFX_API_RETURN_OK) {
            return static_cast<jint>(result);
        }

        jint values[3] = {
                static_cast<jint>(std::max(1u, render_width)),
                static_cast<jint>(std::max(1u, render_height)),
                static_cast<jint>(std::max(1, jitter_phase_count))
        };
        env->SetIntArrayRegion(out_render_size, 0, 3, values);
        return 0;
#endif
    });
}

extern "C" JNIEXPORT jint JNICALL
Java_org_betterLostItems_salts_1anti_1aliasing_client_render_vulkan_fsr_FsrNativeBridge_evaluateFrameNative(
        JNIEnv* env, jclass, jobject frame, jlong presentation_depth, jlong presentation_motion) {
    return guarded<jint>(env, [&]() -> jint {
        std::lock_guard<std::mutex> lock(g_mutex);
        if (!g_initialized || !g_upscaling_supported || !frame) return -1;
#if !defined(SALTS_FSR_WITH_FFX_SDK)
        return -100;
#else
        const auto command_buffer = env->GetLongField(frame, fields.command_buffer);
        const auto fsr_version = env->GetIntField(frame, fields.fsr_version);
        const auto frame_generation = env->GetBooleanField(frame, fields.frame_generation);
        const auto input_color_image = env->GetLongField(frame, fields.input_color_image);
        const auto output_color_image = env->GetLongField(frame, fields.output_color_image);
        const auto depth_image = env->GetLongField(frame, fields.depth_image);
        const auto motion_vector_image = env->GetLongField(frame, fields.motion_vector_image);
        const auto reactive_mask_image = env->GetLongField(frame, fields.reactive_mask_image);
        const auto transparency_mask_image = env->GetLongField(frame, fields.transparency_mask_image);
        const auto hudless_color_image = env->GetLongField(frame, fields.hudless_color_image);
        const auto render_width = env->GetIntField(frame, fields.render_width);
        const auto render_height = env->GetIntField(frame, fields.render_height);
        const auto output_width = env->GetIntField(frame, fields.output_width);
        const auto output_height = env->GetIntField(frame, fields.output_height);
        const auto jitter_x = env->GetFloatField(frame, fields.jitter_x);
        const auto jitter_y = env->GetFloatField(frame, fields.jitter_y);
        const auto reset_history = env->GetBooleanField(frame, fields.reset_history);
        const auto motion_vector_scale_x = env->GetFloatField(frame, fields.motion_vector_scale_x);
        const auto motion_vector_scale_y = env->GetFloatField(frame, fields.motion_vector_scale_y);
        const auto sharpness = env->GetFloatField(frame, fields.sharpness);
        const auto frame_time_delta_ms = env->GetFloatField(frame, fields.frame_time_delta_ms);
        const auto camera_near = env->GetFloatField(frame, fields.camera_near);
        const auto camera_far = env->GetFloatField(frame, fields.camera_far);
        const auto camera_fov_y = env->GetFloatField(frame, fields.camera_fov_y);
        const auto view_space_to_meters = env->GetFloatField(frame, fields.view_space_to_meters);
        const auto camera_position_x = env->GetFloatField(frame, fields.camera_position_x);
        const auto camera_position_y = env->GetFloatField(frame, fields.camera_position_y);
        const auto camera_position_z = env->GetFloatField(frame, fields.camera_position_z);
        const auto camera_up_x = env->GetFloatField(frame, fields.camera_up_x);
        const auto camera_up_y = env->GetFloatField(frame, fields.camera_up_y);
        const auto camera_up_z = env->GetFloatField(frame, fields.camera_up_z);
        const auto camera_right_x = env->GetFloatField(frame, fields.camera_right_x);
        const auto camera_right_y = env->GetFloatField(frame, fields.camera_right_y);
        const auto camera_right_z = env->GetFloatField(frame, fields.camera_right_z);
        const auto camera_forward_x = env->GetFloatField(frame, fields.camera_forward_x);
        const auto camera_forward_y = env->GetFloatField(frame, fields.camera_forward_y);
        const auto camera_forward_z = env->GetFloatField(frame, fields.camera_forward_z);

        if (!command_buffer || !input_color_image || !output_color_image || !depth_image || !motion_vector_image
                || input_color_image == output_color_image || (fsr_version != 2 && fsr_version != 3)
                || render_width <= 0 || render_height <= 0 || output_width <= 0 || output_height <= 0
                || (frame_generation && (!presentation_depth || !presentation_motion))
                || !std::isfinite(jitter_x) || !std::isfinite(jitter_y)
                || !std::isfinite(motion_vector_scale_x) || !std::isfinite(motion_vector_scale_y)
                || !std::isfinite(sharpness) || !std::isfinite(frame_time_delta_ms)
                || !std::isfinite(camera_near) || !std::isfinite(camera_far) || !std::isfinite(camera_fov_y)
                || !std::isfinite(view_space_to_meters)
                || !std::isfinite(camera_position_x) || !std::isfinite(camera_position_y) || !std::isfinite(camera_position_z)
                || !std::isfinite(camera_up_x) || !std::isfinite(camera_up_y) || !std::isfinite(camera_up_z)
                || !std::isfinite(camera_right_x) || !std::isfinite(camera_right_y) || !std::isfinite(camera_right_z)
                || !std::isfinite(camera_forward_x) || !std::isfinite(camera_forward_y) || !std::isfinite(camera_forward_z)
                || !(camera_near > 0) || !(camera_far > camera_near) || !(camera_fov_y > 0)) {
            return -2;
        }

        uint32_t render_w = static_cast<uint32_t>(render_width);
        uint32_t render_h = static_cast<uint32_t>(render_height);
        uint32_t output_w = static_cast<uint32_t>(output_width);
        uint32_t output_h = static_cast<uint32_t>(output_height);
        int requested_fsr_version = fsr_version == 2 ? 2 : 3;
        if (frame_generation == JNI_TRUE && requested_fsr_version != 3) {
            configure_frame_generation_disabled();
            return -20;
        }

        if (frame_generation == JNI_TRUE && !g_frame_generation_ready) {
            if (g_frame_generation_swapchain_context == nullptr
                    || g_frame_generation_swapchain == VK_NULL_HANDLE
                    || g_frame_generation_swapchain_backbuffer_format == FFX_API_SURFACE_FORMAT_UNKNOWN
                    || output_w != g_frame_generation_swapchain_width
                    || output_h != g_frame_generation_swapchain_height) {
                return -20;
            }

            ffxReturnCode_t framegen_result = ensure_frame_generation_context(
                    g_frame_generation_swapchain_width,
                    g_frame_generation_swapchain_height,
                    g_frame_generation_swapchain_backbuffer_format);
            if (framegen_result != FFX_API_RETURN_OK) {
                return static_cast<jint>(framegen_result);
            }
        }

        ffxReturnCode_t result = ensure_upscale_context(requested_fsr_version, render_w, render_h, output_w, output_h);
        if (result != FFX_API_RETURN_OK) {
            return static_cast<jint>(result);
        }

        void* command_list = reinterpret_cast<void*>(static_cast<uintptr_t>(command_buffer));

        ffxDispatchDescUpscale desc{};
        desc.header.type = FFX_API_DISPATCH_DESC_TYPE_UPSCALE;
        desc.commandList = command_list;
        desc.color = color_input(input_color_image, render_w, render_h);
        desc.depth = depth_input(depth_image, render_w, render_h);
        desc.motionVectors = motion_input(motion_vector_image, render_w, render_h);
        desc.reactive = mask_input(reactive_mask_image, render_w, render_h);
        desc.transparencyAndComposition = mask_input(transparency_mask_image, render_w, render_h);
        desc.output = output_color(output_color_image, output_w, output_h);
        // Java retains projection/raster jitter. SR consumes the image-space Y convention:
        // the scene projection applies -2 * jitter_y / render_height. Keep this conversion
        // at the SR boundary; presentation-oriented frame-generation prepare is separate.
        desc.jitterOffset = {jitter_x, -jitter_y};
        desc.motionVectorScale = {motion_vector_scale_x, motion_vector_scale_y};
        desc.renderSize = {render_w, render_h};
        desc.upscaleSize = {output_w, output_h};
        desc.enableSharpening = sharpness > 0.0f;
        desc.sharpness = std::clamp(static_cast<float>(sharpness), 0.0f, 1.0f);
        desc.frameTimeDelta = frame_time_delta_ms > 0.0f ? frame_time_delta_ms : 16.6667f;
        desc.preExposure = 1.0f;
        desc.reset = reset_history == JNI_TRUE;
        // FidelityFX expects the projection-order plane values when reverse-Z is enabled.
        desc.cameraNear = camera_far;
        desc.cameraFar = camera_near;
        desc.cameraFovAngleVertical = camera_fov_y;
        desc.viewSpaceToMetersFactor = view_space_to_meters <= 0.0f ? 1.0f : view_space_to_meters;
        desc.flags = 0;

        result = g_ffx_dispatch(&g_upscale_context, &desc.header);
        if (result != FFX_API_RETURN_OK) {
            return static_cast<jint>(result);
        }

        if (frame_generation == JNI_TRUE) {
            if (!g_frame_generation_ready
                    || g_frame_generation_context == nullptr
                    || g_frame_generation_swapchain_context == nullptr
                    || g_frame_generation_swapchain == VK_NULL_HANDLE) {
                return -20;
            }

            // IDs advance whenever FidelityFX accepts a configured game frame. A gap explicitly
            // resets SDK history after a skipped/failed present, superseded evaluation, or camera cut.
            const bool force_frame_generation_reset = reset_history == JNI_TRUE
                    || g_frame_generation_reset_required
                    || g_frame_generation_prepared_for_present;
            uint64_t frame_generation_id = g_frame_generation_last_configured_frame_id_initialized
                    ? g_frame_generation_last_configured_frame_id + (force_frame_generation_reset ? 2u : 1u)
                    : 0u;
            g_frame_generation_prepared_for_present = false;
            g_frame_generation_reset_required = true;

            ffxConfigureDescFrameGeneration config{};
            config.header.type = FFX_API_CONFIGURE_DESC_TYPE_FRAMEGENERATION;
            config.swapChain = reinterpret_cast<void*>(g_frame_generation_swapchain);
            config.presentCallback = present_capture_enabled() ? diagnostic_present_callback : nullptr;
            config.frameGenerationCallback = frame_generation_dispatch_callback;
            config.frameGenerationCallbackUserContext = &g_frame_generation_context;
            config.frameGenerationEnabled = true;
            config.allowAsyncWorkloads = false;
            config.HUDLessColor = {};
            if (hudless_color_image != 0 && !(present_capture_enabled() && std::getenv("SALTS_FSR_DIAGNOSTIC_NO_HUDLESS"))) {
                config.HUDLessColor = hudless_color(hudless_color_image, output_w, output_h);
            }
            if (present_capture_enabled()) {
            std::lock_guard<std::mutex> capture_lock(g_capture_mutex);
            g_capture_hudless_input = config.HUDLessColor;
        }
            config.flags = 0;
            config.onlyPresentGenerated = false;
            config.generationRect = {
                    0,
                    0,
                    static_cast<int32_t>(output_w),
                    static_cast<int32_t>(output_h)
            };
            config.frameID = frame_generation_id;

            result = g_ffx_configure(&g_frame_generation_context, &config.header);
            if (result != FFX_API_RETURN_OK) {
                configure_frame_generation_disabled();
                return static_cast<jint>(result);
            }
            // FidelityFX observes the ID at configure time, even if preparation or presentation later
            // fails. Future reset gaps must therefore advance from the last configured ID rather than
            // the last successfully presented frame.
            g_frame_generation_last_configured_frame_id = frame_generation_id;
            g_frame_generation_last_configured_frame_id_initialized = true;
            g_frame_generation_pending_frame_id = frame_generation_id;

            ffxDispatchDescFrameGenerationPrepareCameraInfo camera_info{};
            camera_info.header.type = FFX_API_DISPATCH_DESC_TYPE_FRAMEGENERATION_PREPARE_CAMERAINFO;
            camera_info.cameraPosition[0] = camera_position_x;
            camera_info.cameraPosition[1] = camera_position_y;
            camera_info.cameraPosition[2] = camera_position_z;
            camera_info.cameraUp[0] = camera_up_x;
            camera_info.cameraUp[1] = camera_up_y;
            camera_info.cameraUp[2] = camera_up_z;
            camera_info.cameraRight[0] = camera_right_x;
            camera_info.cameraRight[1] = camera_right_y;
            camera_info.cameraRight[2] = camera_right_z;
            camera_info.cameraForward[0] = camera_forward_x;
            camera_info.cameraForward[1] = camera_forward_y;
            camera_info.cameraForward[2] = camera_forward_z;

            ffxDispatchDescFrameGenerationPrepare prepare{};
            prepare.header.type = FFX_API_DISPATCH_DESC_TYPE_FRAMEGENERATION_PREPARE;
            prepare.header.pNext = &camera_info.header;
            prepare.frameID = frame_generation_id;
            prepare.flags = 0;
            prepare.commandList = command_list;
            prepare.renderSize = {render_w, render_h};
            prepare.jitterOffset = {jitter_x, -jitter_y};
            prepare.motionVectorScale = {motion_vector_scale_x, motion_vector_scale_y};
            prepare.frameTimeDelta = desc.frameTimeDelta;
            prepare.unused_reset = force_frame_generation_reset;
            prepare.cameraNear = camera_far;
            prepare.cameraFar = camera_near;
            prepare.cameraFovAngleVertical = camera_fov_y;
            prepare.viewSpaceToMetersFactor = view_space_to_meters <= 0.0f ? 1.0f : view_space_to_meters;
            prepare.depth = resource(presentation_depth,FFX_API_SURFACE_FORMAT_R32_FLOAT,
                    render_w,render_h,FFX_API_RESOURCE_USAGE_DEPTHTARGET,FFX_API_RESOURCE_STATE_GENERIC_READ);
            prepare.motionVectors = resource(presentation_motion,FFX_API_SURFACE_FORMAT_R16G16_FLOAT,
                    render_w,render_h,FFX_API_RESOURCE_USAGE_READ_ONLY,FFX_API_RESOURCE_STATE_GENERIC_READ);

            result = g_ffx_dispatch(&g_frame_generation_context, &prepare.header);
            if (result != FFX_API_RETURN_OK) {
                configure_frame_generation_disabled();
                return static_cast<jint>(result);
            }

            ffxConfigureDescFrameGenerationSwapChainRegisterUiResourceVK ui_config{};
            ui_config.header.type = FFX_API_CONFIGURE_DESC_TYPE_FGSWAPCHAIN_REGISTERUIRESOURCE_VK;
            ui_config.uiResource = {};
            ui_config.flags = 0;
            result = g_ffx_configure(&g_frame_generation_swapchain_context, &ui_config.header);
            if (result != FFX_API_RETURN_OK) {
                configure_frame_generation_disabled();
                return static_cast<jint>(result);
            }

            g_frame_generation_prepared_for_present = true;
        } else if (g_frame_generation_context != nullptr) {
            configure_frame_generation_disabled();
        }

        return 0;
#endif
    });
}

extern "C" JNIEXPORT void JNICALL
Java_org_betterLostItems_salts_1anti_1aliasing_client_render_vulkan_fsr_FsrNativeBridge_releaseRenderResourcesNative(JNIEnv* env,jclass) {
    return guarded<void>(env, [&]() -> void {
        std::lock_guard<std::mutex> lock(g_mutex);
#if defined(SALTS_FSR_WITH_FFX_SDK)
        destroy_frame_generation_context();
        destroy_upscale_context();
#endif
    });
}

extern "C" JNIEXPORT void JNICALL
Java_org_betterLostItems_salts_1anti_1aliasing_client_render_vulkan_fsr_FsrNativeBridge_shutdownNative(
        JNIEnv* env,
        jclass) {
    return guarded<void>(env, [&]() -> void {
        std::lock_guard<std::mutex> lock(g_mutex);

#if defined(SALTS_FSR_WITH_FFX_SDK)
        destroy_frame_generation_swapchain_context();
        destroy_upscale_context();
        unload_runtime();
#endif

        g_initialized = false;
        g_upscaling_supported = false;
        g_frame_generation_ready = false;
    });
}

// The JVM resolves JNI exports lazily. Reject an incomplete override before
// it can own a device, a swapchain or a function pointer.
extern "C" JNIEXPORT jint JNICALL
Java_org_betterLostItems_salts_1anti_1aliasing_client_render_vulkan_fsr_FsrNativeBridge_negotiateNative(JNIEnv* env, jclass, jclass frameType) {
#if defined(SALTS_FSR_WITH_FFX_SDK)
    auto self = &Java_org_betterLostItems_salts_1anti_1aliasing_client_render_vulkan_fsr_FsrNativeBridge_negotiateNative;
#if defined(_WIN32)
    HMODULE module = nullptr;
    if (!GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
                            reinterpret_cast<LPCWSTR>(self), &module)) return 0;
#else
    Dl_info info{};
    if (!dladdr(reinterpret_cast<void*>(self), &info)) return 0;
    auto module = dlopen(info.dli_fname, RTLD_NOW | RTLD_NOLOAD);
    if (!module) return 0;
#endif
#define REQUIRED(name) "Java_org_betterLostItems_salts_1anti_1aliasing_client_render_vulkan_fsr_FsrNativeBridge_" #name
    const char* required[] = {
        REQUIRED(initializeNative),
        REQUIRED(isUpscalingSupportedNative),
        REQUIRED(isFrameGenerationSupportedNative),
        REQUIRED(isFrameGenerationSwapchainActiveNative),
        REQUIRED(isFrameGenerationSwapchainOwnedNative),
        REQUIRED(waitForPresentsNative),
        REQUIRED(disableFrameGenerationNative),
        REQUIRED(discardPreparedFrameNative),
        REQUIRED(flushDiagnosticCaptureNative),
        REQUIRED(readPresentStatisticsNative),
        REQUIRED(createFrameGenerationSwapchainNative),
        REQUIRED(destroyFrameGenerationSwapchainNative),
        REQUIRED(getFrameGenerationSwapchainImagesNative),
        REQUIRED(acquireNextFrameGenerationImageNative),
        REQUIRED(presentFrameGenerationSwapchainNative),
        REQUIRED(queryOptimalSettingsNative),
        REQUIRED(evaluateFrameNative),
        REQUIRED(releaseRenderResourcesNative),
        REQUIRED(shutdownNative),
    };
#undef REQUIRED
    bool complete = std::all_of(std::begin(required), std::end(required),
        [&](const char* name) { return load_symbol(module, name) != nullptr; });
#if !defined(_WIN32)
    dlclose(module);
#endif
    return complete && fields.resolve(env, frameType) ? 1 : 0;
#else
    return 0;
#endif
}
