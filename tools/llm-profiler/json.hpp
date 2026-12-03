// Minimal dependency-free JSON writer (compact, comma handling via a stack).
#pragma once
#include <cmath>
#include <cstdio>
#include <string>
#include <vector>

namespace prof {

inline std::string json_escape(const std::string & s) {
    std::string o;
    for (unsigned char c : s) {
        switch (c) {
            case '"':  o += "\\\""; break;
            case '\\': o += "\\\\"; break;
            case '\n': o += "\\n"; break;
            case '\r': o += "\\r"; break;
            case '\t': o += "\\t"; break;
            default:
                if (c < 0x20) { char b[8]; std::snprintf(b, sizeof b, "\\u%04x", c); o += b; }
                else o += (char) c;
        }
    }
    return o;
}

class JsonWriter {
public:
    JsonWriter & begin_object() { sep(); out_ += '{'; first_.push_back(true); return *this; }
    JsonWriter & end_object()   { out_ += '}'; first_.pop_back(); return *this; }
    JsonWriter & begin_array()  { sep(); out_ += '['; first_.push_back(true); return *this; }
    JsonWriter & end_array()    { out_ += ']'; first_.pop_back(); return *this; }
    JsonWriter & key(const std::string & k) {
        sep(); out_ += '"' + json_escape(k) + "\":"; after_key_ = true; return *this;
    }
    JsonWriter & value(const std::string & s) { sep(); out_ += '"' + json_escape(s) + '"'; return *this; }
    JsonWriter & value(const char * s)        { return value(std::string(s ? s : "")); }
    JsonWriter & value(bool b)                { sep(); out_ += b ? "true" : "false"; return *this; }
    JsonWriter & value(double d) {
        sep();
        if (!std::isfinite(d)) { out_ += "null"; return *this; }
        char b[40]; std::snprintf(b, sizeof b, "%.6g", d); out_ += b; return *this;
    }
    JsonWriter & value(long long v)          { sep(); out_ += std::to_string(v); return *this; }
    JsonWriter & value(unsigned long long v) { sep(); out_ += std::to_string(v); return *this; }
    JsonWriter & value(int v)                { return value((long long) v); }
    JsonWriter & value(unsigned v)           { return value((unsigned long long) v); }
    JsonWriter & value(long v)               { return value((long long) v); }
    JsonWriter & value(unsigned long v)      { return value((unsigned long long) v); }
    template <class T> JsonWriter & field(const std::string & k, const T & v) { key(k); return value(v); }
    const std::string & str() const { return out_; }

private:
    void sep() {
        if (after_key_) { after_key_ = false; return; }
        if (first_.empty()) return;
        if (!first_.back()) out_ += ',';
        first_.back() = false;
    }
    std::string out_;
    std::vector<bool> first_;
    bool after_key_ = false;
};

}  // namespace prof
