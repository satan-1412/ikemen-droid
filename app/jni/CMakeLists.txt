cmake_minimum_required(VERSION 3.10.2)

project(ikemen_vram_proxy)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_C_STANDARD 11)

find_package(bytehook REQUIRED CONFIG)

add_library(gles_vram_proxy SHARED
    src/gles_vram_proxy.cpp
    src/lz4.c
)

target_include_directories(gles_vram_proxy PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/src
)

target_compile_options(gles_vram_proxy PRIVATE
    -O3
    -flto
    -DNDEBUG
    -fno-rtti
    -fomit-frame-pointer
    -fmerge-all-constants
    -fvisibility=hidden
    -fvisibility-inlines-hidden
    -fno-strict-aliasing
    -fdata-sections
    -ffunction-sections
)

target_link_options(gles_vram_proxy PRIVATE
    -flto
    -Wl,--gc-sections
    -Wl,--icf=safe
)

if(ANDROID_ABI STREQUAL "arm64-v8a")
    target_compile_options(gles_vram_proxy PRIVATE
        -moutline-atomics
    )
    target_link_options(gles_vram_proxy PRIVATE
        -Wl,-z,max-page-size=16384
        -Wl,-z,common-page-size=16384
    )
endif()

target_link_libraries(gles_vram_proxy
    bytehook::bytehook
    GLESv2
    EGL
    log
)
