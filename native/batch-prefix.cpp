#include "batch-prefix.hpp"
#include <algorithm>

bool SharedPrefix::intact() const {
    return !tokens_.empty() && llama_memory_seq_pos_max(llama_get_memory(context_), seq_) + 1 == static_cast<llama_pos>(tokens_.size());
}

void SharedPrefix::drop() {
    llama_memory_seq_rm(llama_get_memory(context_), seq_, -1, -1);
    tokens_.clear();
}

size_t SharedPrefix::adopt(int seq, const std::vector<llama_token> &prompt) {
    if (tokens_.empty() || seq == seq_) return 0;
    if (!intact()) { drop(); return 0; } // another user of the context cleared it
    const size_t count = tokens_.size();
    if (prompt.size() <= count || !std::equal(tokens_.begin(), tokens_.end(), prompt.begin())) return 0;
    llama_memory_t memory = llama_get_memory(context_);
    if (llama_memory_seq_pos_max(memory, seq) != -1) return 0; // the lane must be empty
    llama_memory_seq_cp(memory, seq_, seq, 0, static_cast<llama_pos>(count));
    if (llama_memory_seq_pos_max(memory, seq) + 1 == static_cast<llama_pos>(count)) return count;
    llama_memory_seq_rm(memory, seq, -1, -1);
    return 0;
}

bool SharedPrefix::capture(int seq, const std::vector<llama_token> &prompt, size_t boundary) {
    if (!accepts(boundary) || boundary > prompt.size() || seq == seq_) return false;
    if (intact() && tokens_.size() == boundary && std::equal(tokens_.begin(), tokens_.end(), prompt.begin())) return true;
    llama_memory_t memory = llama_get_memory(context_);
    if (llama_memory_seq_pos_max(memory, seq) + 1 != static_cast<llama_pos>(boundary)) return false;
    drop();
    llama_memory_seq_cp(memory, seq, seq_, 0, static_cast<llama_pos>(boundary));
    if (llama_memory_seq_pos_max(memory, seq_) + 1 != static_cast<llama_pos>(boundary)) { drop(); return false; }
    tokens_.assign(prompt.begin(), prompt.begin() + static_cast<std::ptrdiff_t>(boundary));
    return true;
}
