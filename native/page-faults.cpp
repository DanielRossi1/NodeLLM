#include "page-faults.hpp"
#include <cstdlib>
#include <fstream>
#include <sstream>
#include <vector>

PageFaults parse_page_faults(const std::string &stat_line) {
    const auto close = stat_line.rfind(')'); // the command name is in parentheses and may contain spaces
    if (close == std::string::npos) return {};
    std::istringstream in(stat_line.substr(close + 1));
    std::vector<std::string> fields;
    for (std::string field; in >> field;) fields.push_back(field);
    // After ')': fields[0] is field 3 (state), so minflt is fields[7] and majflt is fields[9].
    if (fields.size() < 10) return {};
    return PageFaults{std::strtoull(fields[7].c_str(), nullptr, 10), std::strtoull(fields[9].c_str(), nullptr, 10)};
}

PageFaults read_page_faults() {
    std::ifstream stat("/proc/self/stat");
    std::stringstream text;
    text << stat.rdbuf();
    return parse_page_faults(text.str());
}

// Lines look like "RssAnon:\t  123456 kB"; the kernel reports kibibytes.
static uint64_t status_kilobytes(const std::string &text, const std::string &key) {
    std::istringstream lines(text);
    for (std::string line; std::getline(lines, line);) {
        if (line.compare(0, key.size() + 1, key + ":") != 0) continue;
        return std::strtoull(line.c_str() + key.size() + 1, nullptr, 10) * 1024ull;
    }
    return 0;
}

ResidentMemory parse_resident_memory(const std::string &status_text) {
    return ResidentMemory{status_kilobytes(status_text, "RssFile"), status_kilobytes(status_text, "RssAnon")};
}

ResidentMemory read_resident_memory() {
    std::ifstream status("/proc/self/status");
    std::stringstream text;
    text << status.rdbuf();
    return parse_resident_memory(text.str());
}

uint64_t counter_delta(uint64_t from, uint64_t to) { return to >= from ? to - from : 0; }
static uint64_t between(uint64_t from, uint64_t to) { return counter_delta(from, to); }

PhaseMajorFaults split_major_faults(const PageFaults &planned, const PageFaults &prefilled, bool prefill_finished,
                                    const PageFaults &ended) {
    if (!prefill_finished) return PhaseMajorFaults{between(planned.major, ended.major), 0};
    return PhaseMajorFaults{between(planned.major, prefilled.major), between(prefilled.major, ended.major)};
}
