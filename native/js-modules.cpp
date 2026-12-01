#include "js-modules.hpp"
#include <cstring>
#include <vector>

namespace {

const NodeModule *projectFile(const NodeModules *modules, const std::string &path) {
    return nodellm_modules_find(modules, path.data(), path.size());
}

std::string directoryOf(const std::string &path) {
    auto slash = path.rfind('/');
    return slash == std::string::npos ? std::string() : path.substr(0, slash);
}

/* Joins a directory and a specifier, resolving "." and ".."; false when ".." would leave the project. */
bool resolve(const std::string &directory, const std::string &specifier, std::string &out) {
    std::vector<std::string> parts;
    const std::string joined = directory.empty() ? specifier : directory + "/" + specifier;
    size_t start = 0;
    while (start <= joined.size()) {
        auto end = joined.find('/', start);
        if (end == std::string::npos) end = joined.size();
        std::string part = joined.substr(start, end - start);
        if (part == "..") {
            if (parts.empty()) return false;
            parts.pop_back();
        } else if (!part.empty() && part != ".") {
            parts.push_back(part);
        }
        start = end + 1;
    }
    out.clear();
    for (const auto &part : parts) out += (out.empty() ? "" : "/") + part;
    return !out.empty();
}

/* Module names are project paths. Relative specifiers look in the importer's directory; other names also at the root. */
char *normalizeModule(JSContext *context, const char *base, const char *name, void *opaque) {
    const auto *modules = static_cast<const NodeModules *>(opaque);
    const bool relative = std::strncmp(name, "./", 2) == 0 || std::strncmp(name, "../", 3) == 0;
    const std::vector<std::string> directories = relative ? std::vector<std::string>{directoryOf(base)}
                                                          : std::vector<std::string>{directoryOf(base), std::string()};
    const char *suffixes[] = {"", ".js", "/index.js"};
    for (const auto &directory : directories) {
        for (const char *suffix : suffixes) {
            std::string target;
            if (!resolve(directory, std::string(name) + suffix, target) || !projectFile(modules, target)) continue;
            auto *out = static_cast<char *>(js_malloc(context, target.size() + 1));
            if (out) { std::memcpy(out, target.c_str(), target.size() + 1); }
            return out;
        }
    }
    JS_ThrowReferenceError(context, "Cannot find module '%s' in the project files", name);
    return nullptr;
}

/* Compiles one project module; the module record is what QuickJS links and evaluates. */
JSModuleDef *loadModule(JSContext *context, const char *name, void *opaque) {
    const auto *modules = static_cast<const NodeModules *>(opaque);
    const NodeModule *record = projectFile(modules, name);
    if (!record) {
        JS_ThrowReferenceError(context, "Cannot find module '%s' in the project files", name);
        return nullptr;
    }
    // QuickJS reads its input up to a NUL terminator: the frame is not terminated, so the module is copied first.
    const std::string text(record->source, record->sourceLength);
    JSValue compiled = JS_Eval(context, text.data(), text.size(), name, JS_EVAL_TYPE_MODULE | JS_EVAL_FLAG_COMPILE_ONLY);
    if (JS_IsException(compiled)) return nullptr;
    auto *module = static_cast<JSModuleDef *>(JS_VALUE_GET_PTR(compiled));
    JS_FreeValue(context, compiled);
    return module;
}

/* A statement keyword must be followed by a space, a brace, a star or a quote: "import(" is a call, not a statement. */
bool startsStatement(const std::string &line, const char *keyword) {
    const size_t length = std::strlen(keyword);
    if (line.compare(0, length, keyword) != 0 || line.size() <= length) return false;
    const char next = line[length];
    return next == ' ' || next == '\t' || next == '{' || next == '*' || next == '\'' || next == '"';
}

}  // namespace

bool nodellm_js_is_module_source(const std::string &source) {
    size_t start = 0;
    while (start < source.size()) {
        auto end = source.find('\n', start);
        if (end == std::string::npos) end = source.size();
        size_t first = source.find_first_not_of(" \t\r", start);
        if (first != std::string::npos && first < end) {
            const std::string line = source.substr(first, end - first);
            if (startsStatement(line, "import") || startsStatement(line, "export")) return true;
        }
        start = end + 1;
    }
    return false;
}

void nodellm_js_install_modules(JSRuntime *runtime, const NodeModules *modules) {
    JS_SetModuleLoaderFunc(runtime, normalizeModule, loadModule, const_cast<NodeModules *>(modules));
}

JSValue nodellm_js_evaluate_entry(JSContext *context, const std::string &source, const NodeModules *modules) {
    const NodeModule &entry = modules->records[0];
    const std::string path(entry.source, entry.sourceLength);
    return JS_Eval(context, source.data(), source.size(), path.c_str(), JS_EVAL_TYPE_MODULE);
}
