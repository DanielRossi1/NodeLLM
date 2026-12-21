cmake_minimum_required(VERSION 3.22)
# One shared library, libnodellm-speech, that statically contains sherpa-onnx (C API) and ONNX Runtime and exports
# only the SherpaOnnx* C functions. sherpa-onnx is built first as static libraries (tools/build-speech-onnx.sh) and this
# project only links them, so nothing of ONNX Runtime or its helpers is visible to other native libraries in the process.
set(ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES ON)
project(nodellm_speech LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
if(NOT SHERPA_SOURCE_DIR)
  message(FATAL_ERROR "Set SHERPA_SOURCE_DIR to the pinned sherpa-onnx source (for the C API header)")
endif()
if(NOT SHERPA_BUILD_DIR)
  message(FATAL_ERROR "Set SHERPA_BUILD_DIR to the static sherpa-onnx build directory")
endif()
file(GLOB SHERPA_LIBS "${SHERPA_BUILD_DIR}/lib/*.a")
list(FILTER SHERPA_LIBS EXCLUDE REGEX "sherpa-onnx-c-api|sherpa-onnx-cxx-api")
if(ORT_SHARED_DIR)
  # Host: official shared ONNX Runtime next to the library ($ORIGIN rpath), see tools/build-speech-onnx.sh.
  set(ORT_LIBS "${ORT_SHARED_DIR}/libonnxruntime.so")
  set(CMAKE_BUILD_RPATH "$ORIGIN")
  set(CMAKE_INSTALL_RPATH "$ORIGIN")
else()
  file(GLOB ORT_LIBS "${SHERPA_BUILD_DIR}/_deps/onnxruntime-src/lib/lib*.a")
endif()
add_library(nodellm_speech SHARED speech-version.cpp tts-engine.c tts-jni.c)
target_include_directories(nodellm_speech PRIVATE ${SHERPA_SOURCE_DIR} ${JNI_INCLUDE_DIRS})
set_target_properties(nodellm_speech PROPERTIES OUTPUT_NAME nodellm-speech)
target_link_libraries(nodellm_speech PRIVATE
  "-Wl,--whole-archive" "${SHERPA_BUILD_DIR}/lib/libsherpa-onnx-c-api.a" "-Wl,--no-whole-archive"
  "-Wl,--start-group" ${SHERPA_LIBS} ${ORT_LIBS} "-Wl,--end-group" m dl)
if(ANDROID)
  target_link_libraries(nodellm_speech PRIVATE log)
  target_link_options(nodellm_speech PRIVATE "-Wl,-z,max-page-size=16384")
else()
  target_link_libraries(nodellm_speech PRIVATE pthread)
  target_link_options(nodellm_speech PRIVATE)
endif()
target_link_options(nodellm_speech PRIVATE "-Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/speech-symbols.lds"
  "-Wl,-Bsymbolic" "-Wl,--gc-sections")
