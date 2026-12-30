// Optional, locally linked Linux NGX implementation of the mod's DLSS JNI contract.
// All calls are serialized by DlssRuntime. Never use a Streamline interposer here.
#include <jni.h>
#include <vulkan/vulkan.h>
#include <nvsdk_ngx_helpers.h>
#include <nvsdk_ngx_helpers_vk.h>
#include <cmath>
#include <string>
#include <vector>

namespace {
VkDevice device{};
VkQueue queue{};
NVSDK_NGX_Handle* feature{};
NVSDK_NGX_Parameter *caps{}, *params{};
std::wstring directory;
std::vector<std::string> requirements;
int appId{};
bool supported{};
struct Options {
    NVSDK_NGX_PerfQuality_Value quality{};
    unsigned model{};
    int flags{};
    int width{}, height{}, targetWidth{}, targetHeight{};
    bool operator==(const Options&) const = default;
} requested, active;

int status(NVSDK_NGX_Result result) {
    return NVSDK_NGX_SUCCEED(result) ? 0 : static_cast<int>(result);
}

bool release(JNIEnv* env) {
    if (!feature) return true;
    if (vkQueueWaitIdle(queue) != VK_SUCCESS || status(NVSDK_NGX_VULKAN_ReleaseFeature(feature))) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "Could not retire the NGX feature safely");
        return false;
    }
    feature = nullptr;
    active = {};
    return true;
}

void shutdown(JNIEnv* env) {
    if (!release(env)) return;
    if (params) NVSDK_NGX_VULKAN_DestroyParameters(params);
    if (caps) NVSDK_NGX_VULKAN_DestroyParameters(caps);
    if (device) NVSDK_NGX_VULKAN_Shutdown1(device);
    params = caps = nullptr;
    device = nullptr;
    queue = nullptr;
    requested = {};
    supported = false;
    requirements.clear();
}

NVSDK_NGX_PerfQuality_Value quality(int preset, int height) {
    switch (preset) {
        case 0: return NVSDK_NGX_PerfQuality_Value_MaxQuality;
        case 1: return NVSDK_NGX_PerfQuality_Value_Balanced;
        case 2: return NVSDK_NGX_PerfQuality_Value_MaxPerf;
        case 3: return NVSDK_NGX_PerfQuality_Value_UltraPerformance;
        case 4: return quality(height <= 1080 ? 0 : height <= 1440 ? 1 : 2, height);
        default: return NVSDK_NGX_PerfQuality_Value_DLAA;
    }
}

int create(JNIEnv* env, VkCommandBuffer cmd) {
    if (feature && active == requested) return 0;
    if (!release(env)) return -1;
    for (auto key : {NVSDK_NGX_Parameter_DLSS_Hint_Render_Preset_DLAA,
                     NVSDK_NGX_Parameter_DLSS_Hint_Render_Preset_Quality,
                     NVSDK_NGX_Parameter_DLSS_Hint_Render_Preset_Balanced,
                     NVSDK_NGX_Parameter_DLSS_Hint_Render_Preset_Performance,
                     NVSDK_NGX_Parameter_DLSS_Hint_Render_Preset_UltraPerformance})
        NVSDK_NGX_Parameter_SetUI(params, key, requested.model);
    NVSDK_NGX_DLSS_Create_Params desc{};
    desc.Feature.InWidth = requested.width;
    desc.Feature.InHeight = requested.height;
    desc.Feature.InTargetWidth = requested.targetWidth;
    desc.Feature.InTargetHeight = requested.targetHeight;
    desc.Feature.InPerfQualityValue = requested.quality;
    desc.InFeatureCreateFlags = requested.flags;
    NVSDK_NGX_Handle* next = nullptr;
    int rc = status(NGX_VULKAN_CREATE_DLSS_EXT1(device, cmd, 1, 1, &next, params, &desc));
    if (rc || !next) return rc ? rc : -2;
    feature = next;
    active = requested;
    return 0;
}
}

#define ENTRY(type, name) extern "C" JNIEXPORT type JNICALL \
    Java_org_betterLostItems_salts_1anti_1aliasing_client_render_vulkan_dlss_DlssNativeBridge_##name

ENTRY(jint, abiVersionNative)(JNIEnv*, jclass) { return 6; }

ENTRY(jint, preInitializeNative)(JNIEnv* env, jclass, jstring folder, jstring, jint id) {
    if (!folder || device) return -1;
    auto text = env->GetStringChars(folder, nullptr);
    if (!text) return -2;
    try {
        directory.clear();
        for (jsize i = 0, count = env->GetStringLength(folder); i < count; ++i) {
            unsigned u = text[i];
            if (u >= 0xd800 && u < 0xdc00 && i + 1 < count && text[i+1] >= 0xdc00 && text[i+1] < 0xe000)
                u = 0x10000 + (u - 0xd800) * 1024 + (text[++i] - 0xdc00);
            directory.push_back(static_cast<wchar_t>(u));
        }
    } catch (...) { env->ReleaseStringChars(folder, text); return -3; }
    env->ReleaseStringChars(folder, text);
    if (directory.empty() || directory.front() != L'/') return -4;
    appId = id;
    // This bridge must request both lists before Minecraft creates even its VkInstance.
    unsigned instanceCount{}, deviceCount{};
    const char **instanceNames{}, **deviceNames{};
    int rc = status(NVSDK_NGX_VULKAN_RequiredExtensions(&instanceCount, &instanceNames, &deviceCount, &deviceNames));
    if (rc) return rc;
    try {
        requirements.clear();
        for (unsigned i = 0; i < instanceCount; ++i) requirements.emplace_back(std::string("instance:") + instanceNames[i]);
        for (unsigned i = 0; i < deviceCount; ++i) requirements.emplace_back(std::string("device:") + deviceNames[i]);
    } catch (...) { return -5; }
    return 0;
}

ENTRY(jobjectArray, requirementsNative)(JNIEnv* env, jclass) {
    auto result = env->NewObjectArray(requirements.size(), env->FindClass("java/lang/String"), nullptr);
    if (!result) return nullptr;
    for (size_t i = 0; i < requirements.size(); ++i) {
        auto value = env->NewStringUTF(requirements[i].c_str());
        if (!value) return nullptr;
        env->SetObjectArrayElement(result, i, value);
        env->DeleteLocalRef(value);
    }
    return result;
}

ENTRY(jint, initializeDeviceNative)(JNIEnv* env, jclass, jlong instance, jlong physical, jlong logical,
                                   jlong graphics, jint family) {
    if (device || !instance || !physical || !logical || !graphics || family < 0 || directory.empty()) return -1;
    auto vk = reinterpret_cast<VkInstance>(instance);
    auto gpu = reinterpret_cast<VkPhysicalDevice>(physical);
    auto dev = reinterpret_cast<VkDevice>(logical);
    VkPhysicalDeviceProperties props{};
    vkGetPhysicalDeviceProperties(gpu, &props);
    if (props.vendorID != 0x10de) return 0; // unsupported GPU, leave the renderer untouched
    const wchar_t* path = directory.c_str();
    NVSDK_NGX_FeatureCommonInfo common{};
    common.PathListInfo = {&path, 1};
    auto result = appId > 0
        ? NVSDK_NGX_VULKAN_Init(appId, path, vk, gpu, dev, vkGetInstanceProcAddr, vkGetDeviceProcAddr, &common)
        : NVSDK_NGX_VULKAN_Init_with_ProjectID("15777de6-c4ac-4992-988c-12af5c9c6058",
            NVSDK_NGX_ENGINE_TYPE_CUSTOM, "1.4", path, vk, gpu, dev, vkGetInstanceProcAddr, vkGetDeviceProcAddr, &common);
    if (status(result)) return status(result);
    device = dev;
    queue = reinterpret_cast<VkQueue>(graphics);
    int available = 0;
    if (status(NVSDK_NGX_VULKAN_GetCapabilityParameters(&caps)) || !caps ||
        status(NVSDK_NGX_Parameter_GetI(caps, NVSDK_NGX_Parameter_SuperSampling_Available, &available)) ||
        !available || status(NVSDK_NGX_VULKAN_AllocateParameters(&params)) || !params) {
        shutdown(env);
        return 0;
    }
    supported = true;
    return 0;
}

ENTRY(jboolean, isSupportedNative)(JNIEnv*, jclass) { return supported; }

ENTRY(jint, queryOptimalSettingsNative)(JNIEnv* env, jclass, jint preset, jint model, jboolean hdr,
                                      jint w, jint h, jintArray dimensions, jfloatArray sharpness) {
    if (!supported || preset < 0 || preset > 5 || (model && (model < 11 || model > 13)) || w < 1 || h < 1 ||
        !dimensions || !sharpness || env->GetArrayLength(dimensions) < 6 || env->GetArrayLength(sharpness) < 1) return -1;
    Options next{quality(preset, h), static_cast<unsigned>(model)};
    next.flags = NVSDK_NGX_DLSS_Feature_Flags_MVLowRes | NVSDK_NGX_DLSS_Feature_Flags_DepthInverted |
        NVSDK_NGX_DLSS_Feature_Flags_AutoExposure | (hdr ? NVSDK_NGX_DLSS_Feature_Flags_IsHDR : 0);
    unsigned rw{}, rh{}, minW{}, minH{}, maxW{}, maxH{};
    float sharp{};
    int rc = status(NGX_DLSS_GET_OPTIMAL_SETTINGS(caps, w, h, next.quality, &rw, &rh, &maxW, &maxH, &minW, &minH, &sharp));
    if (rc || !rw || !rh || rw > unsigned(w) || rh > unsigned(h)) return rc ? rc : -2;
    next.width = rw; next.height = rh; next.targetWidth = w; next.targetHeight = h;
    jint values[]{int(rw), int(rh), int(minW), int(minH), int(maxW), int(maxH)};
    env->SetIntArrayRegion(dimensions, 0, 6, values);
    env->SetFloatArrayRegion(sharpness, 0, 1, &sharp);
    requested = next;
    return 0;
}

ENTRY(jint, evaluateNativeV3)(JNIEnv* env, jclass, jlong commands, jlong input, jlong inputView,
    jlong output, jlong outputView, jlong depth, jlong depthView, jlong motion, jlong motionView,
    jint w, jint h, jint ow, jint oh, jfloat jx, jfloat jy, jboolean reset, jlong, jfloat sx, jfloat sy,
    jfloatArray, jfloatArray, jfloatArray, jfloatArray, jintArray formats, jintArray) {
    if (!supported || !commands || !input || !inputView || !output || !outputView || input == output ||
        !depth || !depthView || !motion || !motionView || !formats || env->GetArrayLength(formats) < 4 ||
        w <= 0 || h <= 0 || ow != requested.targetWidth || oh != requested.targetHeight ||
        !std::isfinite(jx) || !std::isfinite(jy) || !std::isfinite(sx) || !std::isfinite(sy)) return -1;
    jint fmt[4];
    env->GetIntArrayRegion(formats, 0, 4, fmt);
    auto cmd = reinterpret_cast<VkCommandBuffer>(commands);
    requested.width = w; requested.height = h;
    bool fresh = !feature || !(active == requested);
    if (int rc = create(env, cmd)) return rc;
    auto image = [&](int i, jlong view, jlong handle) {
        VkImageSubresourceRange range{i == 2 ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
        return NVSDK_NGX_Create_ImageView_Resource_VK(reinterpret_cast<VkImageView>(view),
            reinterpret_cast<VkImage>(handle), range, VkFormat(fmt[i]), i == 1 ? ow : w, i == 1 ? oh : h, i == 1);
    };
    auto color = image(0, inputView, input), target = image(1, outputView, output);
    auto z = image(2, depthView, depth), vectors = image(3, motionView, motion);
    NVSDK_NGX_VK_DLSS_Eval_Params eval{};
    eval.Feature.pInColor = &color;
    eval.Feature.pInOutput = &target;
    eval.pInDepth = &z;
    eval.pInMotionVectors = &vectors;
    eval.InJitterOffsetX = jx; eval.InJitterOffsetY = -jy;
    eval.InReset = reset || fresh;
    // The Java contract expresses the Streamline UV scale. NGX consumes pixel displacements.
    eval.InMVScaleX = sx * w; eval.InMVScaleY = sy * h;
    eval.InRenderSubrectDimensions = {unsigned(w), unsigned(h)};
    return status(NGX_VULKAN_EVALUATE_DLSS_EXT(cmd, feature, params, &eval));
}

ENTRY(jlong, estimatedVramBytesNative)(JNIEnv*, jclass) {
    unsigned long long bytes{};
    unsigned level{}, dev{};
    return supported && !status(NGX_DLSS_GET_STATS_2(caps, &bytes, &level, &dev)) ? jlong(bytes) : -1;
}
ENTRY(void, releaseRenderResourcesNative)(JNIEnv* env, jclass) { release(env); }
ENTRY(void, shutdownNative)(JNIEnv* env, jclass) { shutdown(env); }
