#pragma once
#include <atomic>
#include <cstdint>

// Cancellation by epoch. Every cancel() advances the epoch; a job takes a ticket when it is submitted (before it waits for the
// run slot) and is cancelled once the epoch has moved past its ticket. So a cancel issued while the job is queued or running
// cancels it, and one issued before submission does not.
class CancelEpoch {
public:
    class Ticket {
    public:
        Ticket(const CancelEpoch& owner, uint64_t submitted) : owner_(&owner), submitted_(submitted) {}
        bool cancelled() const { return owner_->epoch_.load() != submitted_; }
    private:
        const CancelEpoch* owner_;
        uint64_t submitted_;
    };
    Ticket submit() const { return Ticket(*this, epoch_.load()); }
    void cancel() { epoch_.fetch_add(1); }
private:
    std::atomic<uint64_t> epoch_{0};
};
