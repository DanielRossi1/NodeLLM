#pragma once
// Anonymous, aligned memory for resident layers and ring slots (not file-backed, so the kernel cannot drop it).
#include <cstddef>
#include <cstdint>
#include <cstdlib>
#include <memory>
#include <cstring>
#include <new>

class AlignedBuffer {
public:
    AlignedBuffer() = default;
    /** Allocates `bytes` (zero-initialized) aligned to 64 bytes; throws std::bad_alloc on failure. */
    explicit AlignedBuffer(size_t bytes) : size_(bytes) {
        void *memory = nullptr;
        if (posix_memalign(&memory, 64, bytes == 0 ? 64 : bytes) != 0 || !memory) throw std::bad_alloc();
        std::memset(memory, 0, bytes);
        data_.reset(static_cast<uint8_t *>(memory));
    }
    uint8_t *get() const { return data_.get(); }
    size_t size() const { return size_; }

private:
    struct Free { void operator()(uint8_t *memory) const { std::free(memory); } };
    std::unique_ptr<uint8_t, Free> data_;
    size_t size_ = 0;
};
