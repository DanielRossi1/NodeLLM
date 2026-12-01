#include "prompt-template.hpp"
#include "prompt-spans.hpp"
#include "prompt-sentinels.hpp"
#include "prompt-history.hpp"
#include "jinja/budget.h"
#include "jinja/parser.h"
#include "jinja/runtime.h"
#include "json.h"
#include <algorithm>
#include <chrono>
#include <stdexcept>

// Tool schemas in one request: must equal MAXIMUM_TOOLS_PER_REQUEST in core/src/main/kotlin/nodellm/core/ModelTools.kt.
static constexpr size_t kMaximumTools = 24;
// Limits of one render of the GGUF template, enforced by native/patches/jinja-budget-*.patch.
static constexpr size_t kRenderSteps = 500000;
static constexpr size_t kRenderBytes = size_t(64) << 20;
static constexpr auto kRenderTime = std::chrono::milliseconds(3000);
/** Prefix of every chat-template render failure; the app maps it to a prompt rejection (NativeGenerationErrors.kt). */
static constexpr const char *kTemplateFailure = "Chat template failed: ";
struct PromptTemplate::State {
    std::string source, bos, eos;
    bool add_bos, add_eos;
    jinja::program program;
};

PromptTemplate::PromptTemplate(std::string source, std::string bos, std::string eos, bool add_bos, bool add_eos) {
    if (source.empty() || source.size() > 65536) throw std::runtime_error("Missing or excessive chat template");
    jinja::lexer lexer;
    auto program = jinja::parse_from_tokens(lexer.tokenize(source));
    state = std::make_unique<State>(State{std::move(source), std::move(bos), std::move(eos),
                                         add_bos, add_eos, std::move(program)});
}
PromptTemplate::~PromptTemplate() = default;

std::string PromptTemplate::execute(const std::vector<std::string> &roles, const std::vector<std::string> &contents,
                                    const std::string &tools_json, bool thinking) const {
    if (roles.size() != contents.size() || roles.empty()) throw std::runtime_error("Invalid messages");
    auto messages = common_json::array();
    for (size_t i = 0; i < roles.size(); ++i) messages.push_back(common_json{{"role", roles[i]}, {"content", contents[i]}});
    jinja::context context(state->source);
    auto globals = common_json{{"messages", messages}, {"bos_token", state->bos},
        {"eos_token", state->eos}, {"add_generation_prompt", true}};
    const auto tools = common_json::parse(tools_json);
    if (!tools.is_array() || tools.size() > kMaximumTools) throw std::runtime_error("Too many or invalid tool schemas for one request");
    if (!tools.empty()) globals["tools"] = tools;
    // Always explicit: Qwen3.5 tests "enable_thinking is true" and MiniCPM5 tests "is true" for the open think block.
    globals["enable_thinking"] = thinking;
    jinja::global_from_json(context, globals, false);
    jinja::runtime runtime(context);
    jinja::render_budget budget(kRenderSteps, kRenderBytes, kRenderTime);
    jinja::render_budget_scope scope(budget);
    std::string prompt;
    try {
        prompt = jinja::runtime::gather_string_parts(runtime.execute(state->program))->as_string().str();
    } catch (const std::exception &error) {
        // raise_exception() derives from std::exception, not runtime_error: name the failure for the caller.
        throw std::runtime_error(std::string(kTemplateFailure) + error.what());
    }
    // Tokenizer inserts these only when its model metadata requests it.
    if (state->add_bos && !state->bos.empty() && prompt.compare(0, state->bos.size(), state->bos) == 0)
        prompt.erase(0, state->bos.size());
    if (state->add_eos && !state->eos.empty() && prompt.size() >= state->eos.size() &&
        prompt.compare(prompt.size() - state->eos.size(), state->eos.size(), state->eos) == 0)
        prompt.erase(prompt.size() - state->eos.size());
    if (prompt.empty() || prompt.size() > 262144) throw std::runtime_error("Excessive or empty prompt");
    return prompt;
}

std::string PromptTemplate::render(const std::vector<std::string> &roles, const std::vector<std::string> &contents,
                                   const std::string &tools_json, bool thinking) const {
    static const PromptControls none;
    return render_pieces(roles, contents, tools_json, thinking, [] () -> const PromptControls & { return none; }).text;
}

PromptRender PromptTemplate::render_pieces(const std::vector<std::string> &roles, const std::vector<std::string> &contents,
                                           const std::string &tools_json, bool thinking,
                                           const ControlProvider &controls) const {
    if (roles.size() != contents.size() || roles.empty()) throw std::runtime_error("Invalid messages");
    const auto untrusted = [&roles](size_t index) { return !(index == 0 && roles[0] == "system"); };
    // Assistant history is the model's own output: only its reasoning is removed, and it is never neutralized.
    const auto neutralizable = [&roles, &untrusted](size_t index) { return untrusted(index) && roles[index] != "assistant"; };
    auto clean = contents;
    for (size_t index = 0; index < clean.size(); ++index) {
        clean[index] = strip_reserved(clean[index], !untrusted(index));
        if (roles[index] == "assistant") clean[index] = strip_reasoning(clean[index]);
    }
    const std::vector<std::string> fixed{state->source, state->bos, state->eos, tools_json};
    const std::string prefix = sentinel_prefix({&roles, &clean, &fixed});
    // Edge whitespace stays outside the frame: a template that trims message text (Qwen3.5, Bonsai) renders the same core
    // in both renders, and one that keeps it renders that whitespace as trusted text. Either way the segments match.
    auto marked = clean;
    auto cores = clean;
    for (size_t index = 0; index < clean.size(); ++index) {
        if (!untrusted(index)) continue;
        const auto edges = split_edge_space(clean[index]);
        cores[index] = edges.core;
        marked[index] = edges.lead + prefix + std::to_string(index) + std::string(kSentinelClose) + edges.trail;
    }
    // The sentinel render gives the segments; a plain render proves the template did not depend on the sentinels.
    if (auto pieces = split_sentinels(execute(roles, marked, tools_json, thinking), prefix, cores, untrusted)) {
        auto expanded = expand_spans(*pieces);
        std::string joined;
        for (const auto &piece : expanded) joined += piece.text;
        auto real = remove_span_frames(execute(roles, clean, tools_json, thinking));
        if (joined == real) return {std::move(real), std::move(expanded), false};
    }
    // Fallback, only when the template reads content in a way the sentinels hide: control markers of user, tool and
    // document text are neutralized; assistant text and tool-call text are left byte for byte.
    const auto &markers = controls();
    auto neutral = clean;
    for (size_t index = 0; index < clean.size(); ++index) {
        if (neutralizable(index)) neutral[index] = neutralize_markers(clean[index], markers.all);
    }
    auto pieces = expand_spans({PromptPiece{execute(roles, neutral, tools_json, thinking), true}});
    std::string text;
    for (auto &piece : pieces) {
        if (!piece.trusted) piece.text = neutralize_markers(piece.text, markers.all);
        text += piece.text;
    }
    return {std::move(text), std::move(pieces), true};
}
