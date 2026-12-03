// Host unit check for stats.hpp and json.hpp: g++ -std=c++17 selftest.cpp && ./a.out
#include <cstdio>
#include <cstring>
#include "json.hpp"
#include "stats.hpp"

static int fails = 0;
#define CHECK(c) do { if (!(c)) { std::printf("FAIL line %d: %s\n", __LINE__, #c); ++fails; } } while (0)
static bool near(double a, double b) { return std::fabs(a - b) < 1e-9; }

int main() {
    std::vector<double> v = {1, 2, 3, 4, 5};
    CHECK(near(prof::percentile_sorted(v, 0), 1));
    CHECK(near(prof::percentile_sorted(v, 50), 3));
    CHECK(near(prof::percentile_sorted(v, 90), 4.6));
    CHECK(near(prof::percentile_sorted(v, 100), 5));
    prof::Summary s = prof::summarize({5, 1, 4, 2, 3});
    CHECK(s.n == 5 && near(s.mean, 3) && near(s.median, 3) && near(s.min, 1) && near(s.max, 5));
    CHECK(near(s.p99, 4.96));
    CHECK(prof::summarize({}).n == 0 && std::isnan(prof::summarize({}).mean));
    CHECK(near(prof::summarize({7}).p99, 7));
    CHECK(prof::json_escape("a\"b\\c\n\t\x01") == "a\\\"b\\\\c\\n\\t\\u0001");
    prof::JsonWriter w;
    w.begin_object().field("s", "x\"y").field("n", 3).key("a").begin_array()
        .value(1.5).value(true).begin_object().field("k", NAN).end_object().end_array().end_object();
    CHECK(w.str() == "{\"s\":\"x\\\"y\",\"n\":3,\"a\":[1.5,true,{\"k\":null}]}");
    std::printf(fails ? "selftest FAILED (%d)\n" : "selftest OK\n", fails);
    return fails ? 1 : 0;
}
