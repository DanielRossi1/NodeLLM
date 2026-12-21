// Marker export so the library has a first-party symbol, and so the shared library is linked as C++ (libstdc++ is
// linked statically below: the sherpa-onnx and ONNX Runtime objects need it and must not depend on the system copy).
extern "C" const char *nodellm_speech_runtime(void) { return "sherpa-onnx-c-api+onnxruntime-static"; }
