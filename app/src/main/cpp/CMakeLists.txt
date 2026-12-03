# The speech bridge: whisper.cpp (third_party/whisper.cpp, the pinned submodule) and a small C++
# layer over it, for the app (libretto_whisper.so, through JNI) and for a test on the desktop.
# Copied from DistillPod's app/src/main/cpp/CMakeLists.txt at commit
# 8b204f715d3d175b49089420c0f31e17b79effee (GPL-3.0-only). Changes: the target names, and the
# desktop test's source and arguments.
cmake_minimum_required(VERSION 3.22.1)
project(libretto_native LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)
# Native inference must be optimized even when the Android UI is debuggable.
# Keep symbols for native crash reports; -O0 makes the CPU model impractical.
set(CMAKE_C_FLAGS_DEBUG "-O2 -g")
set(CMAKE_CXX_FLAGS_DEBUG "-O2 -g")
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(WHISPER_CURL OFF CACHE BOOL "" FORCE)
set(WHISPER_SDL2 OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
add_subdirectory(../../../../third_party/whisper.cpp whisper)
add_library(libretto_bridge STATIC WhisperBridge.cpp)
target_link_libraries(libretto_bridge PUBLIC whisper)
target_include_directories(libretto_bridge PUBLIC .)
if(ANDROID)
    add_library(libretto_whisper SHARED JniBridge.cpp)
    target_link_libraries(libretto_whisper PRIVATE libretto_bridge log)
    # NDK r27 needs explicit ELF LOAD and RELRO alignment for 16 KB Android devices.
    target_link_options(libretto_whisper PRIVATE
        "-Wl,-z,max-page-size=16384"
        "-Wl,-z,common-page-size=16384")
else()
    # The desktop test (app/README.md, "Speech"): bridge_test [<model.bin> <16 kHz mono PCM16 wav>].
    enable_testing()
    add_executable(bridge_test host-test/bridge_test.cpp)
    target_link_libraries(bridge_test PRIVATE libretto_bridge)
    add_test(NAME native_input_validation COMMAND bridge_test)
endif()
