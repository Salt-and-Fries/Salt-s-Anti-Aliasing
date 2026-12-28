// Compile the bridge translation unit with an injected FFX function table. No
// fake runtime or test export is linked into the release library.
#include "../src/salts_fsr_bridge.cpp"
#include <thread>
#include <atomic>
#include <sstream>

#define REQUIRE(c) do { if (!(c)) { std::fprintf(stderr, "%s failed at %d\n", #c, __LINE__); std::exit(1); } } while (false)
static unsigned waits, creates, destroys, maps, unmapped, freed, buffers;
static std::atomic<bool> completed;
static VkResult wait_result = VK_SUCCESS;

static VkResult VKAPI_CALL wait(VkQueue queue) {
    REQUIRE(queue == g_vk_graphics_queue);
    ++waits;
    if (wait_result == VK_SUCCESS)
        while (!completed.load()) std::this_thread::yield();
    return wait_result;
}
static VkResult VKAPI_CALL map(VkDevice, VkDeviceMemory, VkDeviceSize, VkDeviceSize, VkMemoryMapFlags, void** data) {
    if (++maps == 1) return VK_ERROR_MEMORY_MAP_FAILED;
    static unsigned char pixel[4]{1,2,3,255};
    *data = pixel;
    return VK_SUCCESS;
}
static void VKAPI_CALL unmap(VkDevice, VkDeviceMemory) { ++unmapped; }
static void VKAPI_CALL free_memory(VkDevice, VkDeviceMemory, const VkAllocationCallbacks*) { ++freed; }
static void VKAPI_CALL destroy_buffer(VkDevice, VkBuffer, const VkAllocationCallbacks*) { ++buffers; }
static VkBuffer copied;
static bool published;
static void VKAPI_CALL record_copy(VkCommandBuffer, VkImage, VkImageLayout layout, VkBuffer buffer,
                                   uint32_t count, const VkBufferImageCopy*) {
    REQUIRE(layout == VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL && count == 1 && buffer && !published);
    copied = buffer;
}
static void VKAPI_CALL record_barrier(VkCommandBuffer, VkPipelineStageFlags source, VkPipelineStageFlags destination,
                                      VkDependencyFlags, uint32_t, const VkMemoryBarrier*, uint32_t count,
                                      const VkBufferMemoryBarrier* ranges, uint32_t, const VkImageMemoryBarrier*) {
    REQUIRE(source == VK_PIPELINE_STAGE_TRANSFER_BIT && destination == VK_PIPELINE_STAGE_HOST_BIT);
    REQUIRE(count == 1 && copied && ranges[0].buffer == copied);
    REQUIRE(ranges[0].srcAccessMask == VK_ACCESS_TRANSFER_WRITE_BIT && ranges[0].dstAccessMask == VK_ACCESS_HOST_READ_BIT);
    REQUIRE(ranges[0].srcQueueFamilyIndex == VK_QUEUE_FAMILY_IGNORED && ranges[0].dstQueueFamilyIndex == VK_QUEUE_FAMILY_IGNORED);
    REQUIRE(ranges[0].offset == 0 && ranges[0].size == VK_WHOLE_SIZE);
    published = true;
}
static PFN_vkVoidFunction VKAPI_CALL proc(VkDevice, const char* name) {
    if (!strcmp(name, "vkCmdCopyImageToBuffer")) return reinterpret_cast<PFN_vkVoidFunction>(record_copy);
    if (!strcmp(name, "vkCmdPipelineBarrier")) return reinterpret_cast<PFN_vkVoidFunction>(record_barrier);
    if (!strcmp(name, "vkQueueWaitIdle")) return reinterpret_cast<PFN_vkVoidFunction>(wait);
    if (!strcmp(name, "vkMapMemory")) return reinterpret_cast<PFN_vkVoidFunction>(map);
    if (!strcmp(name, "vkUnmapMemory")) return reinterpret_cast<PFN_vkVoidFunction>(unmap);
    if (!strcmp(name, "vkFreeMemory")) return reinterpret_cast<PFN_vkVoidFunction>(free_memory);
    if (!strcmp(name, "vkDestroyBuffer")) return reinterpret_cast<PFN_vkVoidFunction>(destroy_buffer);
    std::abort();
}

// Exercise the actual JNI entry point before any FFX context exists. A valid
// FG request reaches the missing-swapchain check (-20). Malformed frames must
// be rejected as invalid input (-2) before that check or any provider call.
static void check_camera_validation() {
    static jfieldID malformed;
    static jfloat value;
    JNINativeInterface_ table{};
    table.GetFieldID = [](JNIEnv*, jclass, const char*, const char*) {
        static uintptr_t next = 0;
        return reinterpret_cast<jfieldID>(++next);
    };
    table.GetLongField = [](JNIEnv*, jobject, jfieldID id) { return reinterpret_cast<jlong>(id); };
    table.GetIntField = [](JNIEnv*, jobject, jfieldID id) { return id == fields.fsr_version ? 3 : 128; };
    table.GetBooleanField = [](JNIEnv*, jobject, jfieldID) -> jboolean { return JNI_TRUE; };
    table.GetFloatField = [](JNIEnv*, jobject, jfieldID id) {
        return id == malformed ? value : id == fields.camera_far ? 100.0f : 1.0f;
    };
    JNIEnv env{&table};
    REQUIRE(fields.resolve(&env, nullptr));
    g_initialized = g_upscaling_supported = true;
    auto evaluate = [&] {
        return Java_org_betterLostItems_salts_1anti_1aliasing_client_render_vulkan_fsr_FsrNativeBridge_evaluateFrameNative(
            &env, nullptr, reinterpret_cast<jobject>(1), 1, 2);
    };
    REQUIRE(evaluate() == -20);
    for (auto id : {fields.view_space_to_meters,
                    fields.camera_position_x, fields.camera_position_y, fields.camera_position_z,
                    fields.camera_up_x, fields.camera_up_y, fields.camera_up_z,
                    fields.camera_right_x, fields.camera_right_y, fields.camera_right_z,
                    fields.camera_forward_x, fields.camera_forward_y, fields.camera_forward_z}) {
        malformed = id;
        for (auto invalid : {std::numeric_limits<jfloat>::quiet_NaN(), std::numeric_limits<jfloat>::infinity(),
                             -std::numeric_limits<jfloat>::infinity()}) {
            value = invalid;
            REQUIRE(evaluate() == -2);
        }
    }
    fields = {};
    g_initialized = g_upscaling_supported = false;
    std::puts("39 malformed camera inputs rejected before FFX dispatch");
}

static void check_probe_rollback() {
    auto initialize = [](bool with_queues) {
        InitializationGuard rollback;
        g_ffx_module = LoadLibraryW(L"kernel32.dll");
        REQUIRE(g_ffx_module);
        g_ffx_query = [](ffxContext*, ffxQueryDescHeader* header) {
            *reinterpret_cast<ffxQueryDescGetVersions*>(header)->outputCount = 1;
            return ffxReturnCode_t(FFX_API_RETURN_OK);
        };
        g_vk_instance = reinterpret_cast<VkInstance>(1);
        g_vk_device = reinterpret_cast<VkDevice>(2);
        g_vk_physical_device = reinterpret_cast<VkPhysicalDevice>(3);
        g_vk_graphics_queue = reinterpret_cast<VkQueue>(4);
        g_vk_frame_generation_async_compute_queue = reinterpret_cast<VkQueue>(5);
        g_vk_frame_generation_present_queue = reinterpret_cast<VkQueue>(6);
        g_vk_frame_generation_image_acquire_queue = reinterpret_cast<VkQueue>(7);
        g_vk_get_device_proc_addr = proc;
        g_vk_get_instance_proc_addr = [](VkInstance, const char*) -> PFN_vkVoidFunction { std::abort(); };
        g_vk_get_physical_device_surface_support_khr = [](VkPhysicalDevice, uint32_t, VkSurfaceKHR, VkBool32*) {
            return VK_SUCCESS;
        };
        g_vk_get_physical_device_queue_family_properties = [](VkPhysicalDevice, uint32_t*, VkQueueFamilyProperties*) {
            throw std::bad_alloc();
        };
        REQUIRE(load_graphics_completion());
        complete_initialization(with_queues);
    };
    try {
        initialize(true);
        REQUIRE(false);
    } catch (const std::bad_alloc&) {
        REQUIRE(!g_initialized && !g_upscaling_supported && !g_frame_generation_provider_available);
        REQUIRE(!g_ffx_module && !g_ffx_query && !g_vk_graphics_queue && !g_vk_device);
    }
    initialize(false);
    REQUIRE(g_initialized && g_upscaling_supported && !g_frame_generation_queues_available);
    g_initialized = g_upscaling_supported = false;
    unload_runtime();
    std::puts("Throwing queue probe rolled back and retry succeeded");
}

int main() {
    check_camera_validation();
    check_probe_rollback();
    // A missing explicit path must not fall through to a discoverable DLL.
    REQUIRE(!load_ffx_runtime(L"amd_fidelityfx_vk.dll"));
    {
        InitializationGuard guard;
        g_ffx_module = LoadLibraryW(L"kernel32.dll");
        REQUIRE(g_ffx_module && !load_ffx_symbols());
    }
    REQUIRE(!g_ffx_module && !g_ffx_create_context);
    REQUIRE(!load_graphics_completion());
    g_vk_device = reinterpret_cast<VkDevice>(1);
    g_vk_get_device_proc_addr = proc;
    g_vk_graphics_queue = reinterpret_cast<VkQueue>(2);
    REQUIRE(load_graphics_completion() && !g_frame_generation_queues_available);
    g_ffx_create_context = [](ffxContext* out, ffxCreateContextDescHeader*, const ffxAllocationCallbacks*) {
        *out = reinterpret_cast<ffxContext>(uintptr_t(++creates));
        return ffxReturnCode_t(FFX_API_RETURN_OK);
    };
    g_ffx_destroy_context = [](ffxContext* context, const ffxAllocationCallbacks*) {
        REQUIRE(completed.load());
        ++destroys;
        *context = nullptr;
        return ffxReturnCode_t(FFX_API_RETURN_OK);
    };
    g_fsr2_version_id = 2;
    g_fsr3_version_id = 3;
    REQUIRE(ensure_upscale_context(2, 720, 480, 1080, 720) == FFX_API_RETURN_OK);
    std::thread gpu([] { std::this_thread::sleep_for(std::chrono::milliseconds(15)); completed = true; });
    REQUIRE(ensure_upscale_context(3, 720, 480, 1080, 720) == FFX_API_RETURN_OK);
    gpu.join();
    REQUIRE(ensure_upscale_context(3, 540, 360, 1080, 720) == FFX_API_RETURN_OK);
    REQUIRE(waits == 2 && creates == 3 && destroys == 2);
    wait_result = VK_ERROR_DEVICE_LOST;
    try {
        destroy_upscale_context();
        REQUIRE(false);
    } catch (const DrainFailure&) {
        REQUIRE(destroys == 2 && g_upscale_context);
    }
    wait_result = VK_SUCCESS;
    destroy_upscale_context();
    destroy_upscale_context();
    REQUIRE(destroys == 3);
    g_frame_generation_swapchain_context = reinterpret_cast<ffxContext>(3);
    g_frame_generation_swapchain = reinterpret_cast<VkSwapchainKHR>(4);
    g_ffx_dispatch = [](ffxContext*, const ffxDispatchDescHeader*) { return ffxReturnCode_t(FFX_API_RETURN_ERROR); };
    try {
        destroy_frame_generation_swapchain_context();
        REQUIRE(false);
    } catch (const DrainFailure&) {
        REQUIRE(g_frame_generation_swapchain_context && destroys == 3);
    }

    capture_to_buffer({}, {}, reinterpret_cast<VkBuffer>(5), {});
    REQUIRE(published);
    auto directory = std::filesystem::current_path() / ("capture-" + std::to_string(GetCurrentProcessId()));
    _putenv_s("SALTS_FSR_CAPTURE_DIR", directory.string().c_str());
    PresentCaptureSlot slot{};
    slot.width = slot.height = 1;
    g_capture_slots = {slot, slot};
    flush_present_capture();
    REQUIRE(unmapped == 1 && freed == 2 && buffers == 2);
    auto file = directory / "present-frames.json";
    std::ifstream input(file);
    std::ostringstream metadata;
    metadata << input.rdbuf();
    REQUIRE(metadata.str().starts_with("[\n{\"file\":\"present-0-rendered.ppm\""));
    input.close();
    _putenv_s("SALTS_FSR_CAPTURE_DIR", file.string().c_str()); // a file cannot become a directory
    g_capture_inputs = {slot};
    flush_present_capture();
    REQUIRE(g_capture_inputs.empty() && freed == 3 && buffers == 3);
    // A directory occupying the output path fails after a successful mapping.
    _putenv_s("SALTS_FSR_CAPTURE_DIR", directory.string().c_str());
    auto blocked = directory / "blocked-0-rendered.ppm";
    std::filesystem::create_directory(blocked);
    slot.role = "blocked";
    g_capture_slots = {slot};
    flush_present_capture();
    REQUIRE(unmapped == 2 && freed == 4 && buffers == 4);
    std::puts("Graphics-only delayed retirement, denied drain, failed load rollback, capture and cleanup passed");
}
