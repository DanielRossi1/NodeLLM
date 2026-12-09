// Command line of streaming-prefill-bench (see its header comment for the meaning of each option).
#pragma once
#include "storage-bench-io.hpp"

#include <cstdlib>
#include <stdexcept>
#include <string>
#include <vector>

struct Options {
    std::string path, mode;
    int tokens = 0, ubatch = 0, repetitions = 3;
    std::vector<int> depths{1};  // blocks in flight (ring = depth + 2 slots); resident modes ignore it
    storage_bench::IoMode io = storage_bench::IoMode::Buffered;
    bool cold = false;
};

inline Options parse(int argc, char **argv) {
    const char *usage = "usage: streaming-prefill-bench <model.gguf> <mode> <tokens> <ubatch> [repetitions] [--qd N,..] [--io M] [--cold]";
    std::vector<std::string> positional;
    Options options;
    for (int i = 1; i < argc; ++i) {
        const std::string arg = argv[i];
        if (arg == "--cold") options.cold = true;
        else if (arg == "--qd" || arg == "--io") {
            if (++i >= argc) throw std::runtime_error(usage);
            if (arg == "--qd") options.depths = storage_bench::parse_depth_list(argv[i]);
            else options.io = storage_bench::parse_io_mode(argv[i]);
        } else if (arg.rfind("--", 0) == 0 || positional.size() >= 5) {
            throw std::runtime_error(usage);
        } else {
            positional.push_back(arg);
        }
    }
    if (positional.size() < 4) throw std::runtime_error(usage);
    options.path = positional[0];
    options.mode = positional[1];
    options.tokens = std::atoi(positional[2].c_str());
    options.ubatch = std::atoi(positional[3].c_str());
    if (positional.size() > 4) options.repetitions = std::atoi(positional[4].c_str());
    if (options.tokens < 1 || options.ubatch < 1 || options.repetitions < 1) throw std::runtime_error("tokens, ubatch and repetitions must be positive");
    if (options.io == storage_bench::IoMode::Direct) throw std::runtime_error("--io direct: the streamed reader is buffered; O_DIRECT needs a LayerReader change");
    return options;
}

