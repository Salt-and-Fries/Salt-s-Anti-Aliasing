// Link the same static backend as the shipped runtime. Intercept only the
// requested fault at link time. All synchronization, images and queues are real.
#include <windows.h>
#include <vulkan/vulkan.h>
#include <FidelityFX/host/backends/vk/ffx_vk.h>
#include <ffx_api/vk/ffx_api_vk.h>
#include <algorithm>
#include <atomic>
#include <cstdio>
#include <cstdlib>
#include <vector>
#include <string>

#define REQUIRE(cond) do { if (!(cond)) { std::fprintf(stderr, "%s failed at %d\n", #cond, __LINE__); std::exit(1); } } while (false)
#define VK_OK(call) do { const VkResult result = call; if (result != VK_SUCCESS) { std::fprintf(stderr, "%s returned %d\n", #call, result); std::exit(1); } } while (false)
extern "C" void saltsGetPresentStatisticsV1(VkSwapchainKHR, uint64_t*);
static PFN_vkAcquireNextImageKHR acquire;
static PFN_vkQueuePresentKHR present;
static PFN_vkQueueSubmit submitReal;
static PFN_vkEndCommandBuffer endReal;
static PFN_vkBeginCommandBuffer beginReal;
static PFN_vkCreateSemaphore createSemaphoreReal;
static unsigned failSemaphore, wsiCalls;
extern "C" VKAPI_ATTR VkResult VKAPI_CALL vkCreateSemaphore(
    VkDevice device, const VkSemaphoreCreateInfo* info, const VkAllocationCallbacks* callbacks, VkSemaphore* semaphore) {
    if (failSemaphore && --failSemaphore == 0) return VK_ERROR_OUT_OF_HOST_MEMORY;
    return createSemaphoreReal(device, info, callbacks, semaphore);
}
enum class Fault {
    none, acquire, present, suboptimal, suboptimalAcquire, suboptimalAcquireFailedPresent,
    retryAcquire, initialSubmit, endComposition, submitComposition, submitAfterPresent, submitAfterFailedAcquire,
    initAllocator, initFirstSemaphore, initThirdSemaphore, uiCallback,
    fgNormal, fgCallback, fgGame, fgPool, fgBegin, fgEnd, fgDispatch, fgComposite1, fgComposite2, fgCopy1, fgCopy2, fgAfterFailedAcquire,
    fgPresentFatal, fgMixed, fgOverlap
};
static std::atomic<Fault> fault;
static std::atomic<bool> armed, injected, presented;
static VkQueue game, presenter;
static unsigned gameSubmits, presentSubmits;
static bool resetSeen, uiRejected;

// Load the public provider from the built runtime. Its outer FFX allocation
// must be released when the nested Vulkan replacement allocation is denied.
static void checkProviderAllocation(const VkFrameInterpolationInfoFFX& queues, VkSwapchainCreateInfoKHR create,
                                    VkAllocationCallbacks& deny) {
    HMODULE runtime = LoadLibraryExW(SALTS_FFX_RUNTIME, nullptr,
                                     LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_DEFAULT_DIRS);
    REQUIRE(runtime);
    auto createContext = reinterpret_cast<PfnFfxCreateContext>(GetProcAddress(runtime, "ffxCreateContext"));
    REQUIRE(createContext);
    VkSwapchainKHR chain{};
    ffxCreateContextDescFrameGenerationSwapChainVK desc{};
    desc.header.type = FFX_API_CREATE_CONTEXT_DESC_TYPE_FGSWAPCHAIN_VK;
    desc.device = queues.device;
    desc.physicalDevice = queues.physicalDevice;
    desc.createInfo = create;
    desc.swapchain = &chain;
    desc.allocator = &deny;
    desc.gameQueue = {queues.gameQueue.queue, queues.gameQueue.familyIndex};
    desc.presentQueue = {queues.presentQueue.queue, queues.presentQueue.familyIndex};
    desc.imageAcquireQueue = {queues.imageAcquireQueue.queue, queues.imageAcquireQueue.familyIndex};
    struct Counts { bool reject; unsigned attempts, releases; void* address; };
    for (bool reject : {true, false}) {
        Counts counts{reject};
        ffxAllocationCallbacks allocator{};
        allocator.pUserData = &counts;
        allocator.alloc = [](void* user, uint64_t size) -> void* {
            auto& counts = *static_cast<Counts*>(user);
            ++counts.attempts;
            if (counts.reject) return nullptr;
            counts.address = std::malloc(size);
            REQUIRE(counts.address);
            return counts.address;
        };
        allocator.dealloc = [](void* user, void* memory) {
            auto& counts = *static_cast<Counts*>(user);
            REQUIRE(memory && memory == counts.address && !counts.releases);
            ++counts.releases;
            std::free(memory);
        };
        ffxContext context{};
        REQUIRE(createContext(&context, &desc.header, &allocator) == FFX_API_RETURN_ERROR_MEMORY);
        REQUIRE(!context && !chain && counts.attempts == 1 && counts.releases == (reject ? 0u : 1u));
    }
    REQUIRE(FreeLibrary(runtime));
}

static VkResult fail() {
    REQUIRE(!injected);
    injected = true;
    return VK_ERROR_OUT_OF_HOST_MEMORY;
}
extern "C" VKAPI_ATTR VkResult VKAPI_CALL vkQueueSubmit(
    VkQueue queue, uint32_t count, const VkSubmitInfo* infos, VkFence fence) {
    if (armed) {
        REQUIRE(!injected); // No dependent submit after an unsignaled wait.
        REQUIRE(count == 1);
        const auto ordinal = queue == game ? ++gameSubmits : ++presentSubmits;
        if ((queue == game && ((fault == Fault::fgGame && ordinal == 1) ||
                              (fault == Fault::fgDispatch && ordinal == 2) ||
                              (fault == Fault::fgComposite1 && ordinal == 3) ||
                              (fault == Fault::fgComposite2 && ordinal == 4))) ||
            (queue == presenter && ((fault == Fault::fgCopy1 && ordinal == 1) ||
                                    (fault == Fault::fgCopy2 && ordinal == 2) ||
                                    (fault == Fault::fgComposite1 && ordinal == 1) ||
                                    (fault == Fault::fgComposite2 && ordinal == 2) ||
                                     fault == Fault::fgAfterFailedAcquire)))
            return fail();
        if (fault == Fault::retryAcquire || fault == Fault::initialSubmit || fault == Fault::submitAfterFailedAcquire ||
            (fault == Fault::submitComposition && infos->commandBufferCount != 0) ||
            (fault == Fault::submitAfterPresent && presented))
            return fail();
    }
    return submitReal(queue, count, infos, fence);
}
extern "C" VKAPI_ATTR VkResult VKAPI_CALL vkBeginCommandBuffer(VkCommandBuffer command, const VkCommandBufferBeginInfo* info) {
    if (armed && fault == Fault::fgBegin) return fail();
    return beginReal(command, info);
}
extern "C" VKAPI_ATTR VkResult VKAPI_CALL vkEndCommandBuffer(VkCommandBuffer command) {
    if (armed && (fault == Fault::endComposition || fault == Fault::fgEnd)) return fail();
    return endReal(command);
}
static std::atomic<unsigned> errors = 0;

extern "C" VKAPI_ATTR VkResult VKAPI_CALL vkAcquireNextImageKHR(
    VkDevice device, VkSwapchainKHR chain, uint64_t timeout, VkSemaphore signal, VkFence fence, uint32_t* image) {
    if (fault == Fault::acquire || fault == Fault::submitAfterFailedAcquire || fault == Fault::fgAfterFailedAcquire) return VK_ERROR_OUT_OF_DATE_KHR;
    auto result = acquire(device, chain, timeout, signal, fence, image);
    if (result == VK_SUCCESS && (fault == Fault::suboptimalAcquire || fault == Fault::suboptimalAcquireFailedPresent))
        return VK_SUBOPTIMAL_KHR;
    return result;
}
extern "C" VKAPI_ATTR VkResult VKAPI_CALL vkQueuePresentKHR(VkQueue queue, const VkPresentInfoKHR* info) {
    REQUIRE(!injected);
    presented = true;
    ++wsiCalls;
    if (fault == Fault::fgPresentFatal) return fail();
    if (fault == Fault::present || fault == Fault::suboptimalAcquireFailedPresent) {
        // WSI rejection still consumes the wait semaphore. Release the acquired image on destruction.
        VkPipelineStageFlags stage = VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
        VkSubmitInfo submit{VK_STRUCTURE_TYPE_SUBMIT_INFO};
        submit.waitSemaphoreCount = info->waitSemaphoreCount;
        submit.pWaitSemaphores = info->pWaitSemaphores;
        submit.pWaitDstStageMask = &stage;
        REQUIRE(info->waitSemaphoreCount == 1);
        VK_OK(vkQueueSubmit(queue, 1, &submit, VK_NULL_HANDLE));
        return VK_ERROR_OUT_OF_DATE_KHR;
    }
    // Let WSI release both images. The first injected result must survive
    // the suboptimal second image in the same asynchronous entry.
    auto result = present(queue, info);
    if (fault == Fault::fgMixed && wsiCalls == 1 && result == VK_SUCCESS) return VK_ERROR_OUT_OF_DATE_KHR;
    return (fault == Fault::suboptimal || fault == Fault::fgMixed) && result == VK_SUCCESS ? VK_SUBOPTIMAL_KHR : result;
}
static VKAPI_ATTR VkBool32 VKAPI_CALL onError(VkDebugUtilsMessageSeverityFlagBitsEXT,
    VkDebugUtilsMessageTypeFlagsEXT, const VkDebugUtilsMessengerCallbackDataEXT* data, void*) {
    ++errors;
    std::fprintf(stderr,"%s\n", data->pMessage);
    return VK_FALSE;
}

// Record a real Vulkan write instead of requiring the full upscaler. Returning
// an error after recording it must discard the commands and reset the next frame.
static FfxErrorCode generate(const FfxFrameGenerationDispatchDescription* desc, void*) {
    REQUIRE(desc->numInterpolatedFrames == 1 && desc->outputs[0].resource);
    resetSeen = desc->reset;
    auto cmd = static_cast<VkCommandBuffer>(desc->commandList);
    VkMemoryBarrier barrier{VK_STRUCTURE_TYPE_MEMORY_BARRIER};
    barrier.srcAccessMask = VK_ACCESS_MEMORY_WRITE_BIT;
    barrier.dstAccessMask = VK_ACCESS_MEMORY_WRITE_BIT | VK_ACCESS_MEMORY_READ_BIT;
    vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                         0, 1, &barrier, 0, nullptr, 0, nullptr);
    VkImageSubresourceRange range{VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    VkClearColorValue color{{0.1f, 0.3f, 0.7f, 1.0f}};
    vkCmdClearColorImage(cmd, static_cast<VkImage>(desc->outputs[0].resource),
                         VK_IMAGE_LAYOUT_GENERAL, &color, 1, &range);
    vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                         0, 1, &barrier, 0, nullptr, 0, nullptr);
    return fault == Fault::fgCallback ? FFX_ERROR_BACKEND_API_ERROR : FFX_OK;
}

int main(int argc, char**) {
    // The CTest timeout covers both processes, including immediate shutdown.
    PROCESS_INFORMATION peer{};
    if (argc == 1) {
        wchar_t path[32768];
        DWORD length = GetModuleFileNameW(nullptr, path, 32768);
        REQUIRE(length > 0 && length < 32768);
        std::wstring command = L"peer --independent";
        STARTUPINFOW startup{sizeof(STARTUPINFOW)};
        REQUIRE(CreateProcessW(path, command.data(), nullptr, nullptr, FALSE, CREATE_NO_WINDOW,
                               nullptr, nullptr, &startup, &peer));
        CloseHandle(peer.hThread);
    }
    HWND window = CreateWindowW(L"STATIC", L"Salt's FSR proxy test", WS_POPUP, 0, 0, 240, 144,
                                nullptr, nullptr, GetModuleHandle(nullptr), nullptr);
    REQUIRE(window);
    const char* extensions[]{"VK_KHR_surface", "VK_KHR_win32_surface", "VK_EXT_debug_utils"};
    const char* layer = "VK_LAYER_KHRONOS_validation";
    bool validation = std::getenv("SALTS_VALIDATE_PRESENT") != nullptr;
    VkValidationFeatureEnableEXT synchronization = VK_VALIDATION_FEATURE_ENABLE_SYNCHRONIZATION_VALIDATION_EXT;
    VkValidationFeaturesEXT features{VK_STRUCTURE_TYPE_VALIDATION_FEATURES_EXT};
    features.enabledValidationFeatureCount = 1;
    features.pEnabledValidationFeatures = &synchronization;
    VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
    app.apiVersion = VK_API_VERSION_1_2;
    VkInstanceCreateInfo ic{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
    ic.pApplicationInfo = &app;
    ic.enabledExtensionCount = validation ? 3 : 2;
    ic.ppEnabledExtensionNames = extensions;
    ic.enabledLayerCount = validation ? 1 : 0;
    ic.ppEnabledLayerNames = &layer;
    if (validation) ic.pNext = &features;
    VkInstance instance;
    VK_OK(vkCreateInstance(&ic, nullptr, &instance));
    VkDebugUtilsMessengerEXT listener{};
    if (validation) {
        VkDebugUtilsMessengerCreateInfoEXT debug{VK_STRUCTURE_TYPE_DEBUG_UTILS_MESSENGER_CREATE_INFO_EXT};
        debug.messageSeverity = VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT;
        debug.messageType = VK_DEBUG_UTILS_MESSAGE_TYPE_GENERAL_BIT_EXT | VK_DEBUG_UTILS_MESSAGE_TYPE_VALIDATION_BIT_EXT |
                            VK_DEBUG_UTILS_MESSAGE_TYPE_PERFORMANCE_BIT_EXT;
        debug.pfnUserCallback = onError;
        auto create = reinterpret_cast<PFN_vkCreateDebugUtilsMessengerEXT>(vkGetInstanceProcAddr(instance,"vkCreateDebugUtilsMessengerEXT"));
        REQUIRE(create);
        VK_OK(create(instance, &debug, nullptr, &listener));
    }
    VkSurfaceKHR surface;
    VkWin32SurfaceCreateInfoKHR wc{VK_STRUCTURE_TYPE_WIN32_SURFACE_CREATE_INFO_KHR};
    wc.hinstance = GetModuleHandle(nullptr);
    wc.hwnd = window;
    VK_OK(vkCreateWin32SurfaceKHR(instance, &wc, nullptr, &surface));
    uint32_t count = 0;
    VK_OK(vkEnumeratePhysicalDevices(instance, &count, nullptr));
    std::vector<VkPhysicalDevice> devices(count);
    VK_OK(vkEnumeratePhysicalDevices(instance, &count, devices.data()));
    uint32_t family = 0;
    VkPhysicalDevice physical{};
    for (auto candidate : devices) {
        vkGetPhysicalDeviceQueueFamilyProperties(candidate, &count, nullptr);
        std::vector<VkQueueFamilyProperties> families(count);
        vkGetPhysicalDeviceQueueFamilyProperties(candidate, &count, families.data());
        for (family = 0; family < count; ++family) {
            VkBool32 supports;
            VK_OK(vkGetPhysicalDeviceSurfaceSupportKHR(candidate, family, surface, &supports));
            if (supports && families[family].queueCount >= 3 && (families[family].queueFlags & 3) == 3) {
                physical = candidate;
                break;
            }
        }
        if (physical) break;
    }
    REQUIRE(physical);
    float priorities[]{1,1,1};
    VkDeviceQueueCreateInfo qc{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};
    qc.queueFamilyIndex = family; qc.queueCount = 3; qc.pQueuePriorities = priorities;
    VkPhysicalDeviceTimelineSemaphoreFeatures timeline{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_TIMELINE_SEMAPHORE_FEATURES};
    timeline.timelineSemaphore = VK_TRUE;
    const char* swapchainExtension = "VK_KHR_swapchain";
    VkDeviceCreateInfo dc{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO};
    dc.pNext = &timeline; dc.queueCreateInfoCount = 1; dc.pQueueCreateInfos = &qc;
    dc.enabledExtensionCount = 1; dc.ppEnabledExtensionNames = &swapchainExtension;
    VkDevice device;
    VK_OK(vkCreateDevice(physical, &dc, nullptr, &device));
    acquire = reinterpret_cast<PFN_vkAcquireNextImageKHR>(vkGetDeviceProcAddr(device, "vkAcquireNextImageKHR"));
    present = reinterpret_cast<PFN_vkQueuePresentKHR>(vkGetDeviceProcAddr(device, "vkQueuePresentKHR"));
    submitReal = reinterpret_cast<PFN_vkQueueSubmit>(vkGetDeviceProcAddr(device, "vkQueueSubmit"));
    endReal = reinterpret_cast<PFN_vkEndCommandBuffer>(vkGetDeviceProcAddr(device, "vkEndCommandBuffer"));
    createSemaphoreReal = reinterpret_cast<PFN_vkCreateSemaphore>(vkGetDeviceProcAddr(device, "vkCreateSemaphore"));
    beginReal = reinterpret_cast<PFN_vkBeginCommandBuffer>(vkGetDeviceProcAddr(device, "vkBeginCommandBuffer"));
    REQUIRE(acquire && present && submitReal && endReal && beginReal && createSemaphoreReal);
    VkFrameInterpolationInfoFFX queues{};
    queues.physicalDevice = physical; queues.device = device;
    queues.gameQueue.familyIndex = queues.presentQueue.familyIndex = queues.imageAcquireQueue.familyIndex = family;
    vkGetDeviceQueue(device, family, 0, &queues.gameQueue.queue);
    vkGetDeviceQueue(device, family, 1, &queues.presentQueue.queue);
    vkGetDeviceQueue(device, family, 2, &queues.imageAcquireQueue.queue);
    game = queues.gameQueue.queue;
    presenter = queues.presentQueue.queue;
    FfxSwapchainReplacementFunctions api{};
    REQUIRE(ffxGetSwapchainReplacementFunctionsVK(device, &api) == FFX_OK);
    VkCommandPoolCreateInfo poolInfo{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
    poolInfo.queueFamilyIndex = family;
    VkCommandPool pool;
    VK_OK(vkCreateCommandPool(device, &poolInfo, nullptr, &pool));
    unsigned passed = 0;
    for (auto mode : {VK_COMPOSITION_MODE_GAME_QUEUE_FFX, VK_COMPOSITION_MODE_PRESENT_QUEUE_FFX}) {
        queues.compositionMode = mode;
        for (auto failure : {Fault::acquire, Fault::present, Fault::suboptimal, Fault::suboptimalAcquire, Fault::suboptimalAcquireFailedPresent,
                             Fault::retryAcquire, Fault::initialSubmit, Fault::endComposition, Fault::submitComposition,
                             Fault::submitAfterPresent, Fault::submitAfterFailedAcquire, Fault::fgNormal, Fault::fgCallback,
                             Fault::fgGame, Fault::fgPool, Fault::fgBegin, Fault::fgEnd, Fault::fgDispatch, Fault::fgComposite1, Fault::fgComposite2,
                             Fault::fgCopy1, Fault::fgCopy2, Fault::fgAfterFailedAcquire, Fault::fgMixed, Fault::fgPresentFatal,
                             Fault::fgOverlap, Fault::uiCallback, Fault::initAllocator, Fault::initFirstSemaphore, Fault::initThirdSemaphore}) {
            const bool active = failure >= Fault::fgNormal;
            if ((failure == Fault::fgCopy1 || failure == Fault::fgCopy2) &&
                mode != VK_COMPOSITION_MODE_GAME_QUEUE_FFX) continue;
            // Game queue composition combines the initial waits and composition in one submission.
            if (failure == Fault::initialSubmit && mode == VK_COMPOSITION_MODE_GAME_QUEUE_FFX) continue;
            REQUIRE(SetWindowPos(window, nullptr, 0, 0, 256 + int(failure) * 8, 144, SWP_NOZORDER));
            VkSurfaceCapabilitiesKHR cap;
            VK_OK(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(physical, surface, &cap));
            VkSwapchainCreateInfoKHR create{VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR};
            create.surface = surface; create.minImageCount = std::max(2u, cap.minImageCount);
            create.imageFormat = VK_FORMAT_B8G8R8A8_UNORM; create.imageColorSpace = VK_COLOR_SPACE_SRGB_NONLINEAR_KHR;
            create.imageExtent = cap.currentExtent; create.imageArrayLayers = 1;
            create.imageUsage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
            create.preTransform = cap.currentTransform;
            create.compositeAlpha = VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR;
            create.presentMode = VK_PRESENT_MODE_FIFO_KHR;
            VkSwapchainKHR chain{};
            if (failure >= Fault::initAllocator && failure <= Fault::initThirdSemaphore) {
                VkAllocationCallbacks deny{};
                deny.pfnAllocation = [](void*, size_t, size_t, VkSystemAllocationScope) -> void* { return nullptr; };
                deny.pfnReallocation = [](void*, void*, size_t, size_t, VkSystemAllocationScope) -> void* { return nullptr; };
                deny.pfnFree = [](void*, void*) { REQUIRE(false); };
                failSemaphore = failure == Fault::initFirstSemaphore ? 1 : failure == Fault::initThirdSemaphore ? 3 : 0;
                REQUIRE(api.createSwapchainFFX(device, &create, failure == Fault::initAllocator ? &deny : nullptr,
                                               &chain, &queues) == VK_ERROR_OUT_OF_HOST_MEMORY);
                REQUIRE(!chain && failSemaphore == 0);
                if (failure == Fault::initAllocator) {
                    checkProviderAllocation(queues, create, deny);
                    passed += 2;
                }
                ++passed;
                continue;
            }
            VK_OK(api.createSwapchainFFX(device, &create, nullptr, &chain, &queues));
            VK_OK(api.getSwapchainImagesKHR(device, chain, &count, nullptr));
            std::vector<VkImage> images(count);
            VK_OK(api.getSwapchainImagesKHR(device, chain, &count, images.data()));
            const bool overlap = failure == Fault::fgOverlap;
            const unsigned frames = failure == Fault::fgPool ? 1 : overlap ? 12 : (failure == Fault::fgCallback || failure == Fault::fgMixed ? 3 : 2);
            std::vector<VkSemaphore> inFlight;
            wsiCalls = 0;
            for (unsigned frame = 0; frame < frames; ++frame) {
                if (failure == Fault::uiCallback && frame == 1) {
                    uiRejected = false;
                    FfxFrameGenerationConfig config{};
                    config.swapChain = chain;
                    config.presentCallback = [](const FfxPresentCallbackDescription* desc, void*) -> FfxErrorCode {
                        REQUIRE(desc && !desc->isInterpolatedFrame && desc->commandList);
                        uiRejected = true;
                        return FFX_ERROR_BACKEND_API_ERROR;
                    };
                    REQUIRE(ffxSetFrameGenerationConfigToSwapchainVK(&config) == FFX_OK);
                }
                if (active) {
                    FfxFrameGenerationConfig config{};
                    config.swapChain = chain;
                    config.frameGenerationEnabled = true;
                    config.frameGenerationCallback = generate;
                    config.frameID = frame;
                    REQUIRE(ffxSetFrameGenerationConfigToSwapchainVK(&config) == FFX_OK);
                }
                const auto frameFault = frame == 1 || failure == Fault::fgPool ? failure : Fault::none;
                fault = frameFault;
                if (!overlap) wsiCalls = 0;
                gameSubmits = presentSubmits = 0;
                resetSeen = false;
                injected = presented = false;
                VkFenceCreateInfo fc{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
                VkFence fence;
                VK_OK(vkCreateFence(device, &fc, nullptr, &fence));
                uint32_t index;
                if (fault == Fault::retryAcquire) {
                    armed = true;
                    REQUIRE(api.acquireNextImageKHR(device, chain, UINT64_MAX, VK_NULL_HANDLE, fence, &index) == VK_ERROR_OUT_OF_HOST_MEMORY);
                    REQUIRE(injected);
                    armed = injected = false;
                    fault = Fault::none;
                }
                VK_OK(api.acquireNextImageKHR(device, chain, UINT64_MAX, VK_NULL_HANDLE, fence, &index));
                REQUIRE(index == frame % count);
                VK_OK(vkWaitForFences(device, 1, &fence, VK_TRUE, UINT64_MAX));
                vkDestroyFence(device, fence, nullptr);
                VkCommandBufferAllocateInfo alloc{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
                alloc.commandPool = pool; alloc.commandBufferCount = 1;
                VkCommandBuffer cmd;
                VK_OK(vkAllocateCommandBuffers(device, &alloc, &cmd));
                VkCommandBufferBeginInfo begin{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
                VK_OK(vkBeginCommandBuffer(cmd, &begin));
                VkImageMemoryBarrier barrier{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
                barrier.oldLayout = VK_IMAGE_LAYOUT_UNDEFINED;
                barrier.newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
                barrier.image = images.at(index);
                barrier.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
                barrier.srcQueueFamilyIndex = barrier.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
                vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                                    0, 0, nullptr, 0, nullptr, 1, &barrier);
                VK_OK(vkEndCommandBuffer(cmd));
                VkSemaphoreCreateInfo sc{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
                VkSemaphore ready;
                VK_OK(vkCreateSemaphore(device, &sc, nullptr, &ready));
                VkSubmitInfo submit{VK_STRUCTURE_TYPE_SUBMIT_INFO};
                submit.commandBufferCount = 1; submit.pCommandBuffers = &cmd;
                submit.signalSemaphoreCount = 1; submit.pSignalSemaphores = &ready;
                VK_OK(vkQueueSubmit(queues.gameQueue.queue, 1, &submit, VK_NULL_HANDLE));
                VkPresentInfoKHR info{VK_STRUCTURE_TYPE_PRESENT_INFO_KHR};
                info.swapchainCount = 1; info.pSwapchains = &chain; info.pImageIndices = &index;
                info.waitSemaphoreCount = 1; info.pWaitSemaphores = &ready;
                if (fault == Fault::fgPool) failSemaphore = 1;
                armed = !overlap;
                auto result = api.queuePresentKHR(queues.gameQueue.queue, &info);
                if (overlap) {
                    REQUIRE(result == VK_SUCCESS);
                    inFlight.push_back(ready);
                    continue;
                }
                REQUIRE(ffxWaitForPresents(chain) == FFX_OK);
                armed = false;
                if (active) {
                    const bool failureExpected = fault >= Fault::fgGame && fault <= Fault::fgPresentFatal;
                    const bool workerFailure = fault == Fault::fgPresentFatal || fault == Fault::fgCopy1 || fault == Fault::fgCopy2 ||
                        fault == Fault::fgAfterFailedAcquire || (mode == VK_COMPOSITION_MODE_PRESENT_QUEUE_FFX &&
                        (fault == Fault::fgComposite1 || fault == Fault::fgComposite2));
                    if (fault == Fault::fgPool) REQUIRE(failSemaphore == 0);
                    else REQUIRE(injected == failureExpected);
                    if (failureExpected) {
                        REQUIRE(result == VK_ERROR_OUT_OF_HOST_MEMORY || (workerFailure && result == VK_SUCCESS));
                        VK_OK(vkCreateFence(device, &fc, nullptr, &fence));
                        REQUIRE(api.acquireNextImageKHR(device, chain, UINT64_MAX, VK_NULL_HANDLE, fence, &index) ==
                                VK_ERROR_OUT_OF_HOST_MEMORY);
                        vkDestroyFence(device, fence, nullptr);
                    } else {
                        REQUIRE(result == (failure == Fault::fgMixed && frame == 2 ? VK_ERROR_OUT_OF_DATE_KHR : VK_SUCCESS));
                        REQUIRE(resetSeen == (frame == 0 || (failure == Fault::fgCallback && frame == 2)));
                    }
                    uint64_t counters[3]{};
                    saltsGetPresentStatisticsV1(chain, counters);
                    const bool partial = workerFailure && (fault == Fault::fgComposite2 || fault == Fault::fgCopy2);
                    const bool realOnly = fault == Fault::fgCallback || fault == Fault::fgMixed;
                    const uint64_t accepted = fault == Fault::fgPool ? 0 : frame == 0 ? 2 : frame == 2 ? 5 : failureExpected ?
                                              (partial ? 3 : 2) : realOnly ? 3 : 4;
                    const bool rejected = fault == Fault::fgPresentFatal || (failure == Fault::fgMixed && frame > 0);
                    if (counters[0] != accepted + rejected || counters[1] != accepted)
                        std::fprintf(stderr, "fault=%d frame=%u counters=%llu/%llu/%llu expected=%llu rejected=%d\n",
                            int(failure), frame, counters[0], counters[1], counters[2], accepted, rejected);
                    REQUIRE(counters[0] == accepted + rejected && counters[1] == accepted);
                    const uint64_t generated = fault == Fault::fgPool ? 0 : frame == 0 || realOnly || (failureExpected && !partial) ? 1 : 2;
                    REQUIRE(counters[2] == generated);
                    vkDestroySemaphore(device, ready, nullptr);
                    continue;
                }
                const bool failedSubmit = fault == Fault::initialSubmit || fault == Fault::endComposition ||
                    fault == Fault::submitComposition || fault == Fault::submitAfterPresent || fault == Fault::submitAfterFailedAcquire;
                const bool suboptimal = fault == Fault::suboptimal || fault == Fault::suboptimalAcquire;
                REQUIRE(injected == failedSubmit);
                if (fault == Fault::uiCallback) {
                    REQUIRE(uiRejected && !presented && presentSubmits == 0);
                    REQUIRE(gameSubmits == (mode == VK_COMPOSITION_MODE_PRESENT_QUEUE_FFX ? 1 : 0));
                }
                REQUIRE(result == (fault == Fault::uiCallback ? VK_ERROR_INITIALIZATION_FAILED :
                                   failedSubmit ? VK_ERROR_OUT_OF_HOST_MEMORY : fault == Fault::none ? VK_SUCCESS :
                                   suboptimal ? VK_SUBOPTIMAL_KHR : VK_ERROR_OUT_OF_DATE_KHR));
                if (failedSubmit || fault == Fault::uiCallback) {
                    REQUIRE(presented == (fault == Fault::submitAfterPresent));
                    VK_OK(vkCreateFence(device, &fc, nullptr, &fence));
                    REQUIRE(api.acquireNextImageKHR(device, chain, UINT64_MAX, VK_NULL_HANDLE, fence, &index) == result);
                    vkDestroyFence(device, fence, nullptr);
                }
                REQUIRE(ffxWaitForPresents(chain) == FFX_OK);
                uint64_t counters[3]{};
                saltsGetPresentStatisticsV1(chain, counters);
                const bool second = frameFault != Fault::none;
                REQUIRE(counters[0] == (second && presented ? 2 : 1));
                REQUIRE(counters[1] == (second && (fault == Fault::none || suboptimal || fault == Fault::submitAfterPresent) ? 2 : 1));
                REQUIRE(counters[2] == 0);
                REQUIRE(api.getLastPresentCountFFX(chain) == counters[1]);
                vkDestroySemaphore(device, ready, nullptr);
            }
            if (overlap) {
                REQUIRE(ffxWaitForPresents(chain) == FFX_OK);
                uint64_t counters[3]{};
                saltsGetPresentStatisticsV1(chain, counters);
                REQUIRE(counters[0] == frames * 2 && counters[1] == frames * 2 && counters[2] == frames);
                for (auto semaphore : inFlight) vkDestroySemaphore(device, semaphore, nullptr);
            }
            api.destroySwapchainKHR(device, chain, nullptr);
            VK_OK(vkResetCommandPool(device, pool, 0));
            ++passed;
            std::printf("composition=%d fault=%d drained and destroyed\n", int(mode), int(failure));
        }
    }
    vkDestroyCommandPool(device, pool, nullptr);
    vkDestroyDevice(device, nullptr);
    vkDestroySurfaceKHR(instance, surface, nullptr);
    if (listener) reinterpret_cast<PFN_vkDestroyDebugUtilsMessengerEXT>(vkGetInstanceProcAddr(
        instance, "vkDestroyDebugUtilsMessengerEXT"))(instance, listener, nullptr);
    vkDestroyInstance(instance, nullptr);
    DestroyWindow(window);
    REQUIRE(errors == 0);
    REQUIRE(passed == 61);
    if (peer.hProcess) {
        REQUIRE(WaitForSingleObject(peer.hProcess, INFINITE) == WAIT_OBJECT_0);
        DWORD result;
        REQUIRE(GetExitCodeProcess(peer.hProcess, &result) && result == 0);
        CloseHandle(peer.hProcess);
        std::printf("Two independent clients: %u/61 passed, synchronization validation %s\n", passed, validation ? "on" : "off");
    }
}
