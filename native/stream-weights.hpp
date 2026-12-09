#pragma once
// Streamed model weights. Block streaming: resident layers live in anonymous memory, streamed layers are read per pass
// into a ring of slots. Expert mapping (mixture of experts): non-expert tensors are resident and expert tensors are left
// to llama's file mapping. llama.cpp gets the data pointers through llama_tensor_preset_fn; a tensor without a pointer
// is loaded by llama as usual.
#include "page-faults.hpp"
#include "stream-buffer.hpp"
#include "stream-marker-walk.hpp"
#include "stream-plan.hpp"
#include "stream-reader.hpp"
#include "stream-ring.hpp"
#include <atomic>
#include <cstdint>
#include <map>
#include <memory>
#include <string>
#include <unordered_map>
#include <vector>

/** Numbers for NodeDiagnostics, in the order of diagnostic_fields(); NativeLoadSummary.kt mirrors this list. */
struct StreamDiagnostics {
    uint64_t ring_slots = 0, slot_bytes = 0, resident_layers = 0, streamed_layers = 0;
    uint64_t resident_bytes = 0, streamed_bytes_per_pass = 0, fits = 0;
    uint64_t expert_mapping = 0, mapped_expert_bytes = 0;      // 1 in expert mapping mode
    uint64_t decode_tokens = 0, major_faults = 0, minor_faults = 0; // decodes measured since the load
    uint64_t load_mode = 0, budget_bytes = 0; // set by the engine (load-mode.hpp), not by the streamed plan
    StreamStats stats;
};
constexpr int kStreamDiagnosticsFields = 21;
/** Values in fixed order: ringSlots, slotBytes, residentLayers, streamedLayers, residentBytes, streamedBytesPerPass,
 *  fits, passes, reads, bytesRead, readNanos, waitNanos, lastPassBytes, lastPassWaitNanos, expertMapping,
 *  mappedExpertBytes, decodeTokens, majorFaults, minorFaults, loadMode, budgetBytes. */
std::vector<int64_t> diagnostic_fields(const StreamDiagnostics &diagnostics);

class StreamedWeights {
public:
    /**
     * Plans and loads `path` within `budget_bytes`. Nothing to do when the whole model fits (nullptr). A mixture-of-experts
     * model keeps its non-expert tensors resident and maps the experts when those fit; otherwise blocks are streamed.
     * Throws when neither plan fits.
     */
    static std::unique_ptr<StreamedWeights> open(const std::string &path, uint64_t budget_bytes, size_t ring_slots);

    /** llama_tensor_preset_fn: caller-owned data of a planned tensor, nullptr for unknown names. user_data is this. */
    static void *tensor_preset(const char *tensor_name, void *user_data);

    /** The ring fed by the reader thread (block streaming only); the eval callback brackets each block marker with it. */
    StreamRing &ring() { return *ring_; }
    bool streams_blocks() const { return ring_ != nullptr; }
    StreamDiagnostics diagnostics() const;
    const StreamPlan &plan() const { return plan_; }
    /** True when `data` points into a ring slot: a streamed tensor whose slot content is only valid inside its block. */
    bool in_ring(const void *data) const {
        const auto *byte = static_cast<const uint8_t *>(data);
        for (const auto &slot : slots_) if (byte >= slot.get() && byte < slot.get() + plan_.slot_bytes) return true;
        return false;
    }
    StreamMarkerWalk &walk() { return *walk_; }
    /** Status returned for a successful decode that did not walk every block marker in order (stream-marker-walk.hpp). */
    static constexpr int kDecodeUnverified = -100;
    /** Before llama_decode: restarts the marker walk and returns the sweep count to hand to verify_decode. */
    uint64_t begin_decode() { if (!ring_) return 0; walk_->reset(); return ring_->stats().passes; }
    /** After llama_decode: [status], or kDecodeUnverified when a block-streaming decode ran no complete sweep. */
    int verify_decode(uint64_t passes_before, int status) const {
        if (status != 0 || !ring_) return status;
        return ring_->stats().passes > passes_before && walk_->complete() ? 0 : kDecodeUnverified;
    }
    /** Counts one llama_decode of `tokens` tokens and its page faults (called by decode_metered). */
    void account_decode(PageFaults before, PageFaults after, int32_t tokens);

private:
    struct LayerMemory { PlannedLayer planned; AlignedBuffer resident; uint8_t *base = nullptr; };
    StreamedWeights(const std::vector<NamedRange> &tensors, StreamPlan plan, const std::string &path);
    void load_resident(LayerMemory &memory);
    uint64_t read_layer(const LayerMemory &memory, uint8_t *destination) const;

    LayerReader reader_;                            // declared first: the ring's loader uses it
    StreamPlan plan_;
    std::map<int, LayerMemory> layers_;             // every planned layer, by layer number
    std::vector<AlignedBuffer> slots_;              // ring slots, slot = block % slots_.size()
    std::unordered_map<std::string, uint8_t *> tensor_data_;
    std::atomic<uint64_t> decode_tokens_{0}, major_faults_{0}, minor_faults_{0};
    std::unique_ptr<StreamMarkerWalk> walk_;        // block streaming only, like ring_
    std::unique_ptr<StreamRing> ring_;              // declared last: stopped before the memory it reads
};
