#include "prompt-template.hpp"
#include "json.h"
#include "ggml.h"
#include <cstdlib>
#include <iostream>

// Host boundary tests compile only the Jinja interpreter, not inference or Android/JNI.
extern "C" void ggml_abort(const char *, int, const char *, ...) { std::abort(); }

// Optional vocabulary markers: {"controls": {"userDefined": [...], "control": [...]}}.
static PromptControls controls_of(const common_json &input) {
    const auto markers = input.value("controls", common_json::object());
    PromptControls controls;
    for (const auto &text : markers.value("userDefined", common_json::array())) controls.user_defined.push_back(text.get<std::string>());
    for (const auto &text : markers.value("control", common_json::array())) controls.all.push_back(text.get<std::string>());
    controls.all.insert(controls.all.end(), controls.user_defined.begin(), controls.user_defined.end());
    return controls;
}

int main() {
    std::string line;
    while (std::getline(std::cin, line)) {
        try {
            auto input = common_json::parse(line);
            PromptTemplate renderer(input["template"].get<std::string>(), input["bos"].get<std::string>(),
                input["eos"].get<std::string>(), input["addBos"].get<bool>(), input["addEos"].get<bool>());
            std::vector<std::string> roles, contents;
            for (const auto &message : input["messages"]) {
                roles.push_back(message["role"].get<std::string>());
                contents.push_back(message["content"].get<std::string>());
            }
            const auto controls = controls_of(input);
            const auto rendered = renderer.render_pieces(roles, contents, input.value("tools", common_json::array()).dump(),
                input.value("thinking", true), [&controls]() -> const PromptControls & { return controls; });
            auto pieces = common_json::array();
            for (const auto &piece : rendered.pieces) pieces.push_back(common_json{{"text", piece.text}, {"trusted", piece.trusted}});
            std::cout << common_json{{"prompt", rendered.text}, {"pieces", pieces}, {"fallback", rendered.fallback}}.dump() << std::endl;
        } catch (const std::exception &error) {
            std::cout << common_json{{"error", error.what()}}.dump() << std::endl;
        }
    }
}
