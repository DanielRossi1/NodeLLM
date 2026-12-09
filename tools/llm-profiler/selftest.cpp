// Host unit check for stats.hpp, json.hpp, thermal_gate.hpp and the KGSL helpers in sources.hpp.
// Build: see README.md (selftest line).
#include <cstdio>
#include <cstring>
#include "json.hpp"
#include "sources.hpp"
#include "stats.hpp"
#include "thermal_gate.hpp"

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
    CHECK(s.n == 5 && near(s.mean, 3) && near(s.p50, 3) && near(s.min, 1) && near(s.max, 5));
    CHECK(near(s.p99, 4.96));
    CHECK(prof::summarize({}).n == 0 && std::isnan(prof::summarize({}).mean));
    CHECK(near(prof::summarize({7}).p99, 7));
    CHECK(prof::json_escape("a\"b\\c\n\t\x01") == "a\\\"b\\\\c\\n\\t\\u0001");
    prof::JsonWriter w;
    w.begin_object().field("s", "x\"y").field("n", 3).key("a").begin_array()
        .value(1.5).value(true).begin_object().field("k", NAN).end_object().end_array().end_object();
    CHECK(w.str() == "{\"s\":\"x\\\"y\",\"n\":3,\"a\":[1.5,true,{\"k\":null}]}");
    CHECK(prof::format_mib(-1) == "n/a" && prof::format_mib(2048) == "2" && prof::format_mib(0) == "0");
    int st = -1;
    CHECK(prof::parse_thermal_status("Thermal Status: 0\nCached", st) && st == 0);
    CHECK(prof::parse_thermal_status("Thermal Status: 3", st) && st == 3);
    CHECK(!prof::parse_thermal_status("no status here", st) && !prof::parse_thermal_status("Thermal Status: 9", st));
    double c = 0;
    CHECK(prof::parse_battery_temp_c("  level: 22\n  temperature: 264\n", c) && near(c, 26.4));
    CHECK(!prof::parse_battery_temp_c("temperature: x", c) && !prof::parse_battery_temp_c("temperature: 9999", c));
    prof::ThermalGate g;
    CHECK(!prof::gate_passes(g));  // unreadable never passes
    CHECK(prof::gate_reason(g) == "thermal gate not read");
    g.readable = true; g.status = 0; g.battery_c = 26.4;
    CHECK(prof::gate_passes(g));
    g.status = 2;
    CHECK(!prof::gate_passes(g));
    g.status = 1; g.battery_c = 32.6;
    CHECK(!prof::gate_passes(g));
    g.battery_c = 32.5;
    CHECK(prof::gate_passes(g));
    unsigned long long busy = 0, total = 0;
    CHECK(prof::parse_gpubusy("240893 1028128\n", busy, total) && busy == 240893 && total == 1028128);
    CHECK(!prof::parse_gpubusy("5", busy, total) && !prof::parse_gpubusy("", busy, total));
    CHECK(near(prof::gpu_busy_percent(0, 0, 50, 100), 50));
    CHECK(std::isnan(prof::gpu_busy_percent(10, 100, 20, 100)) && std::isnan(prof::gpu_busy_percent(0, 0, 5, 0)));
    CHECK(std::isnan(prof::gpu_busy_percent(50, 100, 10, 200)));  // busy counter went backwards
    std::printf(fails ? "selftest FAILED (%d)\n" : "selftest OK\n", fails);
    return fails ? 1 : 0;
}
