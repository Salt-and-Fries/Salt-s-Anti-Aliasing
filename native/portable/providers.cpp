// Only register providers compiled into this Vulkan runtime. AMD's default
// registry also searches D3D12 drivers and the Windows presentation service.
#include "ffx_provider.h"
#include "ffx_provider_fsr2.h"
#include "ffx_provider_fsr3upscale.h"

static const ffxProvider* const providers[] = {
    &ffxProvider_FSR3Upscale::Instance, &ffxProvider_FSR2::Instance
};

const ffxProvider* GetffxProvider(ffxStructType_t type, uint64_t id, void*) {
    for (auto* candidate : providers)
        if ((!id || candidate->GetId() == id) && candidate->CanProvide(type)) return candidate;
    return nullptr;
}

const ffxProvider* GetAssociatedProvider(ffxContext* context) {
    return static_cast<InternalContextHeader*>(*context)->provider;
}

uint64_t GetProviderVersions(ffxStructType_t type, void*, uint64_t capacity, uint64_t* ids, const char** names) {
    uint64_t count = 0;
    for (auto* candidate : providers) {
        if (count >= capacity) break;
        if (!candidate->CanProvide(type)) continue;
        if (ids) ids[count] = candidate->GetId();
        if (names) names[count] = candidate->GetVersionName();
        ++count;
    }
    return count;
}

uint64_t GetProviderCount(ffxStructType_t type, void* device) {
    return GetProviderVersions(type, device, UINT64_MAX, nullptr, nullptr);
}

extern "C" __attribute__((visibility("default")))
bool saltsBindVulkan(PFN_vkGetInstanceProcAddr resolve, VkInstance instance) {
    if (!resolve || !instance) return false;
#define BIND_PROC(name) \
    name = reinterpret_cast<PFN_##name>(resolve(instance, #name)); \
    if (!name) return false;
    SALTS_VK_CALLS(BIND_PROC)
#undef BIND_PROC
    return true;
}
