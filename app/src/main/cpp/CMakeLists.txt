cmake_minimum_required(VERSION 3.22.1)

project(enforcer_native LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

# Optional standalone NativeActivity mode (defaults to OFF for SurfaceView/GLSurfaceView + Compose host)
option(ENFORCER_USE_NATIVE_ACTIVITY "Build standalone android_native_app_glue entry point" OFF)

set(ENGINE_SOURCES
    engine/common/binary_reader.cpp
    engine/vfs/ue1_vfs.cpp
    engine/ue1/ue1_package.cpp
    engine/ue1/ue1_bsp.cpp
    engine/ue1/ue1_actors.cpp
    engine/ue1/xcm_bsp_parser.cpp
    engine/ue1/ue1_texture.cpp
    engine/sim/enforcer_sim.cpp
    engine/renderer/gles3_renderer.cpp
    engine/jni_bridge.cpp
)

if(ENFORCER_USE_NATIVE_ACTIVITY)
    list(APPEND ENGINE_SOURCES
        engine/native_activity_main.cpp
        ${ANDROID_NDK}/sources/android/native_app_glue/android_native_app_glue.c
    )
endif()

add_library(enforcer_native SHARED ${ENGINE_SOURCES})

target_include_directories(enforcer_native PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
    ${CMAKE_CURRENT_SOURCE_DIR}/engine
)

if(ENFORCER_USE_NATIVE_ACTIVITY)
    target_include_directories(enforcer_native PRIVATE
        ${ANDROID_NDK}/sources/android/native_app_glue
    )
    target_compile_definitions(enforcer_native PRIVATE ENFORCER_USE_NATIVE_ACTIVITY=1)
    target_link_options(enforcer_native PRIVATE -u ANativeActivity_onCreate)
endif()

target_compile_options(enforcer_native PRIVATE
    -Wall
    -Wextra
    -Wpedantic
    -Wno-unused-parameter
    -fvisibility=hidden
    $<$<CONFIG:Release>:-O2 -DNDEBUG>
    $<$<CONFIG:Debug>:-O0 -g>
)

# Android 15+ 16KB ELF page-size alignment for 64-bit ABIs / Google Play readiness
if(CMAKE_ANDROID_ARCH_ABI STREQUAL "arm64-v8a" OR CMAKE_ANDROID_ARCH_ABI STREQUAL "x86_64")
    target_link_options(enforcer_native PRIVATE
        -Wl,-z,max-page-size=16384
    )
endif()

find_library(log-lib log REQUIRED)
find_library(android-lib android REQUIRED)
find_library(egl-lib EGL REQUIRED)
find_library(glesv3-lib GLESv3 REQUIRED)

target_link_libraries(enforcer_native PRIVATE
    ${log-lib}
    ${android-lib}
    ${egl-lib}
    ${glesv3-lib}
)
