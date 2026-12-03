#include "sysfs.hpp"

#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>

namespace prof {

bool read_text(const std::string & path, std::string & out) {
    FILE * f = std::fopen(path.c_str(), "r");
    if (!f) return false;
    out.clear();
    char buf[4096];
    size_t n;
    while ((n = std::fread(buf, 1, sizeof buf, f)) > 0) out.append(buf, n);
    bool ok = !std::ferror(f);
    std::fclose(f);
    return ok;
}

bool read_ll(const std::string & path, long long & out) {
    std::string s;
    if (!read_text(path, s) || s.empty()) return false;
    char * end = nullptr;
    long long v = std::strtoll(s.c_str(), &end, 10);
    if (end == s.c_str()) return false;
    out = v;
    return true;
}

bool read_key_kb(const std::string & path, const char * key, long long & out) {
    std::string s;
    if (!read_text(path, s)) return false;
    size_t klen = std::strlen(key);
    size_t pos = 0;
    while (pos < s.size()) {
        size_t eol = s.find('\n', pos);
        if (eol == std::string::npos) eol = s.size();
        if (s.compare(pos, klen, key) == 0 && pos + klen < s.size() && s[pos + klen] == ':') {
            out = std::strtoll(s.c_str() + pos + klen + 1, nullptr, 10);
            return true;
        }
        pos = eol + 1;
    }
    return false;
}

long long monotonic_ns() {
    using namespace std::chrono;
    return duration_cast<nanoseconds>(steady_clock::now().time_since_epoch()).count();
}

}  // namespace prof
