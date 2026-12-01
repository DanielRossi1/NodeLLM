#pragma once
// Length of the stable system prefix of a prompt, computed from renders only so the rule is testable without a model.
#include <algorithm>
#include <cstddef>
#include <exception>
#include <functional>
#include <string>
#include <vector>

namespace prefix_boundary {

/** Renders a conversation (roles and contents, in order) to tokens; may throw when the template rejects it. */
template <typename Token>
using Render = std::function<std::vector<Token>(const std::vector<std::string> &, const std::vector<std::string> &)>;

template <typename Token>
size_t common_length(const std::vector<Token> &left, const std::vector<Token> &right) {
    const size_t limit = std::min(left.size(), right.size());
    size_t count = 0;
    while (count < limit && left[count] == right[count]) ++count;
    return count;
}

/**
 * Tokens of the system message alone, shared with the whole prompt. A template may reject a lone system message
 * (Jinja raise_exception when no user turn exists); then two renders with different placeholder user turns share
 * exactly the tokens before the user text starts, and that common part stands for the system prefix.
 * Returns 0 when there is no usable prefix of at least [minimum] tokens or when the prompt is not longer than it.
 */
template <typename Token>
size_t system_prefix_length(const Render<Token> &render, const std::string &system, const std::vector<Token> &prompt, size_t minimum) {
    std::vector<Token> alone;
    try {
        alone = render({"system"}, {system});
    } catch (const std::exception &) {
        try {
            const std::vector<std::string> roles{"system", "user"};
            const auto first = render(roles, {system, "a"});
            const auto second = render(roles, {system, "b"});
            alone.assign(first.begin(), first.begin() + static_cast<std::ptrdiff_t>(common_length(first, second)));
        } catch (const std::exception &) {
            return 0;
        }
    }
    const size_t shared = common_length(alone, prompt);
    return shared < minimum || shared >= prompt.size() ? 0 : shared;
}

} // namespace prefix_boundary
