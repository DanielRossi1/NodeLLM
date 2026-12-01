#pragma once
#include "prompt-segments.hpp"
#include <functional>
#include <memory>
#include <string>
#include <vector>

/** Pinned llama.cpp Jinja interpreter; text messages only, no tool permissions or execution. */
class PromptTemplate {
public:
    using ControlProvider = std::function<const PromptControls &()>;

    PromptTemplate(std::string source, std::string bos, std::string eos, bool add_bos, bool add_eos);
    ~PromptTemplate();
    /** Rendered text only, without isolation of untrusted messages. */
    std::string render(const std::vector<std::string> &roles, const std::vector<std::string> &contents,
                       const std::string &tools_json = "[]", bool thinking = true) const;
    /**
     * Rendered text plus its trusted/untrusted pieces. Message 0 with role "system" is node-generated and trusted;
     * every other message is untrusted. Verified against a plain render; otherwise the untrusted messages are neutralized.
     */
    PromptRender render_pieces(const std::vector<std::string> &roles, const std::vector<std::string> &contents,
                               const std::string &tools_json, bool thinking, const ControlProvider &controls) const;
private:
    struct State;
    std::unique_ptr<State> state;
    std::string execute(const std::vector<std::string> &roles, const std::vector<std::string> &contents,
                        const std::string &tools_json, bool thinking) const;
};
