cmake_minimum_required(VERSION 3.22)
# 16 KiB page-size compatible binaries: the NDK reads this variable while project() loads the toolchain file.
set(ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES ON)
project(nodellm LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)
option(NODE_REUSE_CONTEXT "Reuse inference allocation; benchmark control only" ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
# CPU backend variants (android_armv8.0_1 … android_armv9.2_2) are separate libraries chosen at run
# time by ggml scoring; this needs shared ggml/llama libraries and therefore the shared C++ runtime.
set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)
set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
set(CMAKE_SHARED_LINKER_FLAGS "${CMAKE_SHARED_LINKER_FLAGS} -Wl,-z,max-page-size=16384")
# The ggml CPU variants and the OpenCL backend are MODULE libraries, which CMAKE_SHARED_LINKER_FLAGS does not cover.
set(CMAKE_MODULE_LINKER_FLAGS "${CMAKE_MODULE_LINKER_FLAGS} -Wl,-z,max-page-size=16384")
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
# Vision projectors: only the libmtmd target is built (the checkout adds it standalone under LLAMA_BUILD_MTMD, without
# the other tools). No video (needs an ffmpeg subprocess; LLAMA_SUBPROCESS stays OFF, which also forces MTMD_VIDEO OFF)
# and no extra dependencies: stb, miniaudio and the hash helper come from the checkout's vendor directory.
set(LLAMA_BUILD_MTMD ON CACHE BOOL "" FORCE)
set(LLAMA_SUBPROCESS OFF CACHE BOOL "" FORCE)
set(MTMD_VIDEO OFF CACHE BOOL "" FORCE)
# OpenCL GPU backend (docs/inference-device.md): a loadable module like the CPU variants. It links the Khronos ICD loader
# stub (never packaged) and is opened only when the master selects the GPU, so CPU runs never touch the driver.
set(GGML_OPENCL ON CACHE BOOL "" FORCE)
set(GGML_OPENCL_EMBED_KERNELS ON CACHE BOOL "" FORCE)
set(GGML_OPENCL_USE_ADRENO_KERNELS ON CACHE BOOL "" FORCE)
set(GGML_OPENCL_TARGET_VERSION 200 CACHE STRING "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
# Path remapping: debug info and __FILE__ would otherwise store the build host's absolute paths (the checkout under the
# home directory, and the .tools copies inside it). Mapping the repository root to "." changes no code generation.
# Set before add_subdirectory so the llama.cpp and ggml targets inherit it.
get_filename_component(NODELLM_REPO_ROOT "${CMAKE_SOURCE_DIR}/.." ABSOLUTE)
set(NODELLM_PATH_REMAP "-ffile-prefix-map=${NODELLM_REPO_ROOT}=. -fdebug-prefix-map=${NODELLM_REPO_ROOT}=.")
set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} ${NODELLM_PATH_REMAP}")
set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} ${NODELLM_PATH_REMAP}")
if(NOT LLAMA_SOURCE_DIR)
  message(FATAL_ERROR "Set LLAMA_SOURCE_DIR to the pinned llama.cpp source")
endif()
add_subdirectory(${LLAMA_SOURCE_DIR} llama-build)
# Image generation: stable-diffusion.cpp is built standalone by tools/build-native.sh (its vendored ggml would
# collide with llama's targets in one tree) and linked here as static archives; -Bsymbolic keeps its private
# ggml copy from interposing libnodellm's symbols. Skipped when SD_SOURCE_DIR/SD_BUILD_DIR are not passed.
if(SD_SOURCE_DIR AND SD_BUILD_DIR)
  add_library(nodellm_sd SHARED diffusion-jni.cpp)
  set_target_properties(nodellm_sd PROPERTIES OUTPUT_NAME nodellm-sd)
  target_include_directories(nodellm_sd PRIVATE ${SD_SOURCE_DIR}/include)
  file(GLOB_RECURSE sd_ggml_libs "${SD_BUILD_DIR}/ggml/src/libggml*.a")
  target_link_libraries(nodellm_sd PRIVATE ${SD_BUILD_DIR}/libstable-diffusion.a ${sd_ggml_libs} ${OpenCL_LIBRARY} android log dl)
  target_link_options(nodellm_sd PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,-Bsymbolic")
endif()
include(template-sources.cmake)
add_library(nodellm SHARED bridge.cpp bridge-generate.cpp generate-request-jni.cpp load-request-jni.cpp kv-memory-jni.cpp tokenize.cpp engine-memory.cpp cpu-backend.cpp log-install.cpp generation.cpp gpu-backend.cpp gpu-selftest.cpp gpu-selftest-jni.cpp ngram-draft.cpp suffix-index.cpp draft-selector.cpp mtp-draft.cpp speculative-decoder.cpp speculative-accept.cpp sampling.cpp visual-grammar.cpp thought-grammar.cpp structured-grammar.cpp grammar-after-sampling.cpp grammar-vocab.cpp grammar-drafter.cpp speculative-draft.cpp sampling-probe.cpp token-piece-probe.cpp prompt-template.cpp prompt-tokens.cpp prompt-controls.cpp prompt-count.cpp stream-plan.cpp page-faults.cpp generation-telemetry.cpp decode-meter.cpp stream-reader.cpp stream-ring.cpp stream-weights.cpp streaming-gguf.cpp streaming-setup.cpp streaming-callback.cpp streaming-jni.cpp tuning-jni.cpp runtime-signals-jni.cpp request-runtime.cpp compute-pool.cpp generation-abort.cpp prefix-snapshot-file.cpp prefix-snapshot-llama.cpp prefix-snapshot-engine.cpp prefix-snapshot-jni.cpp prompt-prefill.cpp step-checkpoint-engine.cpp batch-group.cpp batch-step-run.cpp batch-prefix.cpp batch-engine.cpp slot-run.cpp slot-jni.cpp projector-file.cpp vision-projector.cpp vision-projector-jni.cpp image-prompt.cpp image-eval.cpp image-cells.cpp image-text.cpp image-generation.cpp answer-loop.cpp ${NODE_TEMPLATE_SOURCES})
target_compile_definitions(nodellm PRIVATE NODE_REUSE_CONTEXT=$<BOOL:${NODE_REUSE_CONTEXT}>)
target_link_libraries(nodellm PRIVATE llama ggml mtmd android log dl)
# Keep common before src: both directories have a different unicode.h.
target_include_directories(nodellm PRIVATE ${LLAMA_SOURCE_DIR}/include ${LLAMA_SOURCE_DIR}/ggml/include ${LLAMA_SOURCE_DIR}/common ${LLAMA_SOURCE_DIR}/vendor ${LLAMA_SOURCE_DIR}/tools/mtmd ${LLAMA_SOURCE_DIR}/src)
target_link_options(nodellm PRIVATE "-Wl,-z,max-page-size=16384")
include(sandbox.cmake)
include(python.cmake)
# Lua and SQLite sandboxes: static cores (lua.cmake, sqlite.cmake) behind one JNI shared library each, staged as
# libnodellm_lua.so and libnodellm_sqlite.so; loaded by SandboxLuaNative and SandboxSqliteNative.
include(cmake/lua.cmake)
include(cmake/sqlite.cmake)
add_library(nodellm_lua_jni SHARED lua-jni.c)
set_target_properties(nodellm_lua_jni PROPERTIES OUTPUT_NAME nodellm_lua C_STANDARD 99 C_EXTENSIONS ON)
target_link_libraries(nodellm_lua_jni PRIVATE nodellm_lua)
target_link_options(nodellm_lua_jni PRIVATE "-Wl,-z,max-page-size=16384")
add_library(nodellm_sqlite_jni SHARED sqlite-jni.c)
set_target_properties(nodellm_sqlite_jni PROPERTIES OUTPUT_NAME nodellm_sqlite C_STANDARD 99 C_EXTENSIONS ON)
target_link_libraries(nodellm_sqlite_jni PRIVATE nodellm_sqlite)
target_link_options(nodellm_sqlite_jni PRIVATE "-Wl,-z,max-page-size=16384")
# Sequential read bench for the device (native/storage-bench.cpp). The lib*.so name lets tools/build-native.sh stage it
# with the JNI libraries; a debug build runs it through run-as from the app's nativeLibraryDir.
add_executable(storage-bench storage-bench.cpp)
set_target_properties(storage-bench PROPERTIES OUTPUT_NAME libstorage-bench.so)
target_link_options(storage-bench PRIVATE "-Wl,-z,max-page-size=16384")
