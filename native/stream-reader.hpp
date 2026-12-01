#pragma once
// Explicit storage reads for streamed layers: pread into caller memory, never through page faults.
#include <cstdint>
#include <string>

class LayerReader {
public:
    /** Opens the model read-only; throws std::runtime_error when the file cannot be opened. */
    explicit LayerReader(const std::string &path);
    ~LayerReader();
    LayerReader(const LayerReader &) = delete;
    LayerReader &operator=(const LayerReader &) = delete;

    /** Reads exactly `bytes` at absolute `offset` into `destination`, then drops those pages from the page cache.
     *  Throws std::runtime_error on error or short read (the model file changed or was truncated). */
    void read_exact(uint64_t offset, uint64_t bytes, uint8_t *destination) const;

private:
    int fd_ = -1;
};
