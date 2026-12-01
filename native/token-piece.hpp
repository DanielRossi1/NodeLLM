#pragma once
#include <llama.h>
#include <array>
#include <vector>
#include <stdexcept>

// Reused per generation: semantic control markers must reach the protocol parser.
// EOG is handled by the caller before rendering; this does not change token sampling.
class TokenPiece {
    const llama_vocab *vocab;
    std::array<char,256> small{};
    std::vector<char> large;
    const char *current = nullptr;
    int length = 0;
public:
    explicit TokenPiece(const llama_vocab *source) : vocab(source) {}
    void decode(llama_token token, bool render_special = true) {
        length = llama_token_to_piece(vocab,token,small.data(),small.size(),0,render_special);
        current = small.data();
        if (length < 0) {
            if (length < -16384) throw std::runtime_error("Token piece too large");
            large.resize(-length);
            length = llama_token_to_piece(vocab,token,large.data(),large.size(),0,render_special);
            current = large.data();
            if (length > static_cast<int>(large.size())) throw std::runtime_error("Token piece exceeds buffer");
        } else if (length > static_cast<int>(small.size())) throw std::runtime_error("Token piece exceeds buffer");
        if (length < 0) throw std::runtime_error("Token decoding failed");
    }
    const char *data() const { return current; }
    int size() const { return length; }
};
