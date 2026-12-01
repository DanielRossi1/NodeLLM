// Host test: the system prefix is found even when the template rejects a lone system message (Qwen3.5 raise_exception).
#include "prefix-boundary.hpp"
#include <cstdio>
#include <cstdlib>
#include <stdexcept>

namespace {
using Tokens = std::vector<int>;

void expect(bool condition, const char *what) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", what); std::exit(1); }
}

// Fake template: system tokens are ids 1..system.size(); a user turn starts with marker 900 and then one id per byte.
Tokens render_fake(const std::vector<std::string> &roles, const std::vector<std::string> &contents, bool rejects_lone_system) {
    if (rejects_lone_system && roles.size() == 1) throw std::domain_error("Jinja Exception: No user query found in messages.");
    Tokens out;
    for (size_t index = 0; index < roles.size(); ++index) {
        if (roles[index] == "system") {
            for (const char byte : contents[index]) out.push_back(static_cast<unsigned char>(byte));
        } else {
            out.push_back(900);
            for (const char byte : contents[index]) out.push_back(static_cast<unsigned char>(byte) + 1000);
        }
    }
    return out;
}

Tokens prompt_for(const std::string &system, const std::string &user, bool rejects) {
    return render_fake({"system", "user"}, {system, user}, rejects);
}
} // namespace

int main() {
    const std::string system(40, 's'); // 40 tokens: above the minimum of 32 used by the engine
    using prefix_boundary::Render;
    const size_t minimum = 32;

    // 1. A template that accepts a lone system message: the boundary is the system part of the prompt.
    Render<int> accepts = [](const std::vector<std::string> &r, const std::vector<std::string> &c) { return render_fake(r, c, false); };
    expect(prefix_boundary::system_prefix_length<int>(accepts, system, prompt_for(system, "Ciao", false), minimum) == 40,
           "system-only render gives the system prefix");

    // 2. Same prompt, template rejects a lone system message (std::exception, not runtime_error): placeholder fallback.
    Render<int> rejects = [](const std::vector<std::string> &r, const std::vector<std::string> &c) { return render_fake(r, c, true); };
    const auto prompt = prompt_for(system, "Ciao", true);
    expect(prefix_boundary::system_prefix_length<int>(rejects, system, prompt, minimum) == 41,
           "fallback stops at the user marker, after the system prefix");

    // 3. User text that starts like the placeholder must not extend the prefix past the user turn.
    const auto same_start = prompt_for(system, "abc", true);
    expect(prefix_boundary::system_prefix_length<int>(rejects, system, same_start, minimum) == 41,
           "placeholder-like user text does not extend the prefix");

    // 4. Template rejects every render: no prefix, no exception escapes.
    Render<int> always = [](const std::vector<std::string> &, const std::vector<std::string> &) -> Tokens {
        throw std::runtime_error("Jinja Exception: always");
    };
    expect(prefix_boundary::system_prefix_length<int>(always, system, prompt, minimum) == 0, "all renders rejected gives 0");

    // 5. Prefix shorter than the minimum, or a prompt that is only the system prefix: not used.
    const std::string short_system(10, 's');
    expect(prefix_boundary::system_prefix_length<int>(rejects, short_system, prompt_for(short_system, "Ciao", true), minimum) == 0,
           "short system prefix is ignored");
    expect(prefix_boundary::system_prefix_length<int>(accepts, system, render_fake({"system"}, {system}, false), minimum) == 0,
           "prompt with no user turn is not a prefix of itself");
    std::puts("prefix-boundary: 5 checks passed");
    return 0;
}
