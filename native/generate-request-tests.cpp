#include "generate-request.hpp"
#include <cstdio>
#include <cstdlib>

static void expect(bool condition, const char *message) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", message); std::exit(1); }
}

static GenerateRequest valid() {
    GenerateRequest request;
    request.maximum_tokens = 16;
    request.temperature = 0.7f;
    request.top_p = 0.9f;
    return request;
}

static bool rejects(GenerateRequest request, int context = 4096) {
    try { prepare_generate_request(request, context); return false; } catch (const std::runtime_error &) { return true; }
}

int main() {
    auto request = valid();
    request.sampling.dry_penalty_last_n = -1;
    prepare_generate_request(request, 2048);
    expect(request.sampling.seed == LLAMA_DEFAULT_SEED, "seed -1 selects the llama default");
    expect(request.sampling.dry_penalty_last_n == 2048, "DRY window -1 resolves to the whole context");

    request = valid(); request.sampling.dry_penalty_last_n = -1;
    prepare_generate_request(request, 32768);
    expect(request.sampling.dry_penalty_last_n == 2048, "DRY window -1 is capped at 2048 on a long context");
    request = valid(); request.sampling.dry_penalty_last_n = 30000;
    prepare_generate_request(request, 1024);
    expect(request.sampling.dry_penalty_last_n == 1024, "an explicit DRY window never exceeds the context");
    request = valid(); request.sampling.dry_penalty_last_n = 5000;
    prepare_generate_request(request, 32768);
    expect(request.sampling.dry_penalty_last_n == 2048, "an explicit DRY window is capped at 2048");
    request = valid(); request.sampling.dry_penalty_last_n = 0;
    prepare_generate_request(request, 4096);
    expect(request.sampling.dry_penalty_last_n == 0, "DRY window 0 stays off");
    request = valid(); request.sampling.dry_penalty_last_n = -2;
    expect(rejects(request), "DRY window below -1 is rejected before the clamp");

    request = valid(); request.seed = 4294967294LL; request.sampling.dry_penalty_last_n = 0;
    prepare_generate_request(request, 2048);
    expect(request.sampling.seed == 4294967294u, "largest explicit seed is kept");

    request = valid(); request.seed = 4294967295LL;
    expect(rejects(request), "seed above uint32 range is rejected");
    request = valid(); request.seed = -2;
    expect(rejects(request), "seed below -1 is rejected");
    request = valid(); request.sampling.reasoning_budget = -1;
    expect(rejects(request), "negative reasoning budget is rejected");
    request = valid(); request.sampling.cache_owner.assign(129, 'a');
    expect(rejects(request), "cache owner over 128 bytes is rejected");
    request = valid(); request.sampling.visual_format = 3;
    expect(rejects(request), "unknown visual format is rejected");
    request = valid(); request.sampling.dry_penalty_last_n = 40000;
    expect(rejects(request), "DRY window above 32768 is rejected");
    request = valid(); request.sampling.presence_penalty = 3;
    expect(rejects(request), "presence penalty outside -2..2 is rejected");
    request = valid(); request.sampling.structured_grammar.assign(65537, 'a');
    expect(rejects(request), "structured grammar above 64 KiB is rejected");
    request = valid(); request.sampling.structured_grammar = "answer ::= \"x\"\n"; request.sampling.visual_format = 1;
    expect(rejects(request), "structured grammar with a visual grammar is rejected");
    request = valid(); request.sampling.structured_grammar = "answer ::= \"x\"\n";
    prepare_generate_request(request, 2048);
    expect(request.sampling.structured_grammar.size() == std::string("answer ::= \"x\"\n").size(), "structured grammar passes through unchanged");
    std::puts("generate-request checks passed");
    return 0;
}
