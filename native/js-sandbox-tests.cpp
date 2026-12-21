// Host checks of the QuickJS sandbox with project modules: relative, root and parent-relative imports, refusals and errors.
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include "js-sandbox.hpp"
#include <initializer_list>
#include <utility>

namespace {
std::string record(const std::string &name, const std::string &text) {
    return std::to_string(name.size()) + " " + std::to_string(text.size()) + "\n" + name + text;
}
// Runs [source] as the project file [entry]; the remaining pairs are project files (name, text).
std::string project(const std::string &entry, const std::string &source, std::initializer_list<std::pair<std::string, std::string>> files = {}) {
    std::string frame = record("", entry);
    for (const auto &file : files) frame += record(file.first, file.second);
    NodeModules modules{};
    if (nodellm_modules_parse(frame.data(), frame.size(), &modules) != 0) { std::fprintf(stderr, "frame rejected\n"); std::exit(1); }
    return nodellm_js_run(source, modules.count ? &modules : nullptr);
}
void expectText(const std::string &actual, const std::string &text, const char *label) {
    if (actual.find(text) == std::string::npos) { std::fprintf(stderr, "FAIL %s (wanted %s):\n%s\n", label, text.c_str(), actual.c_str()); std::exit(1); }
}
}  // namespace

int main() {
    expectText(nodellm_js_run("print(1 + 1)", nullptr), "OK\n2\n", "plain script keeps its behaviour");
    expectText(project("tests/main.js", "import { somma } from './utils.js';\nprint(somma(2, 3));\n",
                       {{"tests/utils.js", "export function somma(a, b) { return a + b; }\n"}}), "OK\n5\n", "relative import from the entry directory");
    expectText(project("tests/main.js", "import h from 'helper';\nprint(h);\n", {{"helper.js", "export default 'root';\n"}}),
               "OK\nroot\n", "bare name falls back to the project root");
    expectText(project("a/b/main.js", "import t from '../../top.js';\nprint(t);\n", {{"top.js", "export default 'up';\n"}}),
               "OK\nup\n", "parent-relative import within the project");
    expectText(project("tests/main.js", "import './missing.js';\n", {}), "Cannot find module './missing.js' in the project files",
               "missing module is named in the error");
    expectText(project("tests/main.js", "import x from '../../../secret.js';\n", {{"secret.js", "export default 1;\n"}}),
               "Cannot find module", "imports cannot leave the project");
    expectText(project("tests/main.js", "import './bad.js';\n", {{"tests/bad.js", "throw new Error('boom');\n"}}), "ERROR\n", "a throwing module fails the run");
    expectText(project("tests/main.js", "import './bad.js';\n", {{"tests/bad.js", "let = ;\n"}}), "ERROR\n", "a syntax error in a module fails the run");
    expectText(project("tests/main.js", "import './c.js';\nprint('x');\n", {{"tests/c.js", "export const c = 1;\n"}, {"tests/d.js", "export const d = 2;\n"}}),
               "OK\nx\n", "unrelated files are not required");
    expectText(project("main.js", "print(typeof require, typeof process)\n", {}), "OK\nundefined undefined\n", "no host globals in a project run");
    expectText(project("main.js", "counter = 41;\nprint(counter + 1);\n", {{"other.js", "export const x = 1;\n"}}),
               "OK\n42\n", "classic entry with project files keeps sloppy assignment");
    expectText(project("main.js", "// import later\nconst s = 'export x';\nprint(s.length);\n", {}), "OK\n8\n",
               "import or export inside a comment or string does not make a module");
    // Regression (21 December): the host reports a run stopped by its deadline as timed out through this fixed line.
    expectText(nodellm_js_run("while (true) {}", nullptr), "ERROR\nJavaScript time limit exceeded", "an endless loop reports the time limit");
    std::puts("JavaScript module host checks passed: relative, root and parent imports; missing, escaping and failing modules refused; host globals absent");
    return 0;
}
