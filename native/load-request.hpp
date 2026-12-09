#pragma once
#include <jni.h>
#include <cstdint>
#include <string>

/** Everything nativeLoad needs, read by field name from the Kotlin NativeLoadRequest (load-request-jni.cpp). */
struct LoadRequest {
    std::string path;
    int context_size = 0, threads = 0, threads_batch = 0;
    int cache_k = 1, cache_v = 1;      // ggml_type ids of the K and V caches (core KvFormat)
    bool streaming = false, weights_in_ram = false, gpu = false;
    bool flash_memory_guard = false;   // opt-in: fused attention when the unfused scores exceed 128 MiB (flash-attention-policy.hpp)
    bool mtp_drafts = false;            // MTP draft head when the GGUF has one (resident loads); the master setting turns it off
    int mtp_draft_rows = -1;           // MTP draft rows: -1 default (16384), 0 full head, K the first K rows (nodellm_options)
    int batch_size = 0, micro_batch_size = 0;
    int64_t streaming_reserve = 0;
    int placement = 0;                 // diagnostics: 0 automatic, 2 PLAIN_MMAP, 3 block streaming, 4 PLAIN_MMAP with read-ahead
};

LoadRequest read_load_request(JNIEnv *env, jobject object);
