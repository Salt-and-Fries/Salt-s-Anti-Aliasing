cmake_minimum_required(VERSION 3.24)
project(salts_present_faults LANGUAGES CXX)
find_package(Vulkan REQUIRED)
enable_testing()
add_executable(fsr_present_faults present_faults.cpp)
target_compile_features(fsr_present_faults PRIVATE cxx_std_20)
target_compile_definitions(fsr_present_faults PRIVATE VK_USE_PLATFORM_WIN32_KHR WIN32_LEAN_AND_MEAN NOMINMAX)
file(TO_CMAKE_PATH "${SALTS_FFX_SDK}/ffx-api/bin/amd_fidelityfx_vk.dll" ffx_runtime)
target_compile_definitions(fsr_present_faults PRIVATE SALTS_FFX_RUNTIME=L\"${ffx_runtime}\")
target_include_directories(fsr_present_faults PRIVATE "${SALTS_FFX_SDK}/sdk/include" "${SALTS_FFX_SDK}/ffx-api/include")
target_link_libraries(fsr_present_faults PRIVATE
    "${SALTS_FFX_SDK}/ffx-api/bin/ffx_sdk/ffx_backend_vk_x64.lib"
    "${SALTS_FFX_SDK}/ffx-api/bin/ffx_sdk/ffx_fsr2_x64.lib"
    Vulkan::Vulkan)
add_test(NAME proxy_acquire_and_present_faults COMMAND fsr_present_faults)
set_tests_properties(proxy_acquire_and_present_faults PROPERTIES TIMEOUT 30)
