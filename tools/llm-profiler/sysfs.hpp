// Tolerant readers for /proc and /sys files: absence or EACCES never throws.
#pragma once
#include <string>

namespace prof {

bool read_text(const std::string & path, std::string & out);           // false if unreadable
bool read_ll(const std::string & path, long long & out);               // first integer in file
bool read_key_kb(const std::string & path, const char * key, long long & out);  // "Key:  123 kB"
long long monotonic_ns();

}  // namespace prof
