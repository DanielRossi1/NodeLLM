#include "sampling-options.hpp"
#include <cstdio>
#include <cstdlib>

static void expect(bool condition, const char *message) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", message); std::exit(1); }
}

static bool rejects(const SamplingOptions &options) {
    try { validate_penalties(options); return false; } catch (const std::runtime_error &) { return true; }
}

int main() {
    SamplingOptions defaults;
    expect(!rejects(defaults), "neutral defaults are accepted");
    expect(defaults.dry_multiplier == 0 && defaults.dry_sequence_breakers.size() == 4, "DRY is off by default with four breakers");

    SamplingOptions valid = defaults;
    valid.presence_penalty = 2; valid.frequency_penalty = -2; valid.dry_multiplier = 5; valid.dry_base = 4;
    valid.dry_allowed_length = 20; valid.dry_penalty_last_n = 32768; valid.dry_sequence_breakers = {"\n", "0123456789abcdef"};
    expect(!rejects(valid), "range boundaries are accepted");

    const float nan = std::nanf(""), inf = HUGE_VALF;
    SamplingOptions bad = defaults;
    bad.presence_penalty = nan; expect(rejects(bad), "NaN presence penalty is rejected"); bad = defaults;
    bad.frequency_penalty = inf; expect(rejects(bad), "infinite frequency penalty is rejected"); bad = defaults;
    bad.presence_penalty = 2.5f; expect(rejects(bad), "presence penalty above 2 is rejected"); bad = defaults;
    bad.dry_multiplier = -0.1f; expect(rejects(bad), "negative DRY multiplier is rejected"); bad = defaults;
    bad.dry_base = 0.9f; expect(rejects(bad), "DRY base below 1 is rejected"); bad = defaults;
    bad.dry_allowed_length = 0; expect(rejects(bad), "DRY allowed length 0 is rejected"); bad = defaults;
    bad.dry_penalty_last_n = -1; expect(rejects(bad), "unresolved DRY window -1 is rejected by the sampler"); bad = defaults;
    bad.dry_penalty_last_n = 32769; expect(rejects(bad), "DRY window above the context maximum is rejected"); bad = defaults;
    bad.dry_sequence_breakers.assign(9, "x"); expect(rejects(bad), "more than eight breakers is rejected"); bad = defaults;
    bad.dry_sequence_breakers = {""}; expect(rejects(bad), "empty breaker is rejected"); bad = defaults;
    bad.dry_sequence_breakers = {std::string("a\0b", 3)}; expect(rejects(bad), "breaker with NUL is rejected"); bad = defaults;
    bad.dry_sequence_breakers = {std::string(65, 'x')}; expect(rejects(bad), "breaker longer than 64 bytes is rejected");

    const auto items = split_breakers(std::string("\n\0:\0\"\0*\0", 8));
    expect(items.size() == 4 && items[0] == "\n" && items[1] == ":" && items[2] == "\"" && items[3] == "*", "NUL-terminated breakers split in order");
    expect(split_breakers("").empty(), "no breakers encodes an empty list");
    bool malformed = false;
    try { split_breakers("abc"); } catch (const std::runtime_error &) { malformed = true; }
    expect(malformed, "unterminated breaker is rejected");

    std::puts("Native sampling option checks passed: range boundaries, NaN/inf rejection, DRY window resolution, breaker encoding");
    return 0;
}
