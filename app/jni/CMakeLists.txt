cmake_minimum_required(VERSION 3.10.2)

project(ikemen_vram_proxy)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

find_package(bytehook REQUIRED CONFIG)

add_library(gles_vram_proxy SHARED
    src/gles_vram_proxy.cpp
)

target_include_directories(gles_vram_proxy PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/src
)

target_compile_options(gles_vram_proxy PRIVATE
    -O3
    -fvisibility=hidden
    -fno-strict-aliasing
    -fdata-sections
    -ffunction-sections
)

target_link_options(gles_vram_proxy PRIVATE
    -Wl,--gc-sections
)

target_link_libraries(gles_vram_proxy
    bytehook::bytehook
    GLESv2
    EGL
    log
)

