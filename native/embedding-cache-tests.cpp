#include "embedding-cache.hpp"
#include <cstdio>
#include <cstdlib>

static void expect(bool ok, const char *what) { if (!ok) { std::fprintf(stderr, "FAIL: %s\n", what); std::exit(1); } }

int main() {
    EmbeddingCache cache(250 * sizeof(float));
    const auto a = embedding_key("p1:256", "aa", 234, 12), b = embedding_key("p1:256", "bb", 234, 12);
    expect(a != embedding_key("p2:256", "aa", 234, 12) && a != embedding_key("p1:512", "aa", 234, 12), "scope is part of the key");
    expect(a != embedding_key("p1:256", "aa", 160, 12) && a != embedding_key("p1:256", "aa", 234, 11), "chunk shape is part of the key");
    expect(cache.find(a) == nullptr, "empty cache misses");
    expect(cache.put(a, std::vector<float>(150, 1.0f)) && cache.put(b, std::vector<float>(150, 2.0f)), "two entries stored");
    expect(cache.entries() == 1 && cache.find(a) == nullptr && cache.find(b), "least recently used leaves first");
    expect(cache.put(a, std::vector<float>(150, 3.0f)) && cache.find(b) == nullptr && (*cache.find(a))[0] == 3.0f, "replace keeps the newest values");
    expect(!cache.put(b, std::vector<float>(500, 0.0f)) && cache.bytes() == 150 * sizeof(float), "an entry over the bound is refused");
    cache.find(a); cache.put(b, std::vector<float>(100, 2.0f));
    expect(cache.find(a) != nullptr && cache.find(b) != nullptr && cache.bytes() == 250 * sizeof(float), "recent entry survives eviction");
    cache.set_capacity(0);
    expect(cache.entries() == 0 && cache.bytes() == 0 && !cache.put(a, std::vector<float>(1, 0.0f)), "capacity 0 frees and disables");
    std::puts("embedding-cache tests passed");
}
