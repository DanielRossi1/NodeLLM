// Host test for /proc/<pid>/stat parsing (pure). Build: g++ -std=c++17 -Wall -Wextra -Werror -I native native/page-faults-tests.cpp native/page-faults.cpp
#include "page-faults.hpp"
#include <cstdio>
#include <cstdlib>

static void expect(bool condition, const char *message) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", message); std::exit(1); }
}

int main() {
    // Field 10 (minflt) is 1234 and field 12 (majflt) is 56; the command name has a space and a parenthesis.
    const PageFaults plain = parse_page_faults("4242 (nodellm.android) S 1 2 3 4 5 6 1234 8 56 9 10");
    expect(plain.minor == 1234 && plain.major == 56, "minflt and majflt are fields 10 and 12");
    const PageFaults tricky = parse_page_faults("77 (my (app) x) R 1 2 3 4 5 6 99 8 11 9");
    expect(tricky.minor == 99 && tricky.major == 11, "the last parenthesis ends the command name");
    expect(parse_page_faults("garbage").major == 0 && parse_page_faults("1 (x) S 1").minor == 0, "unreadable stat gives zeros");
    const ResidentMemory resident = parse_resident_memory("Name:\tnodellm\nRssAnon:\t  2048 kB\nRssFile:\t 1024 kB\nVmSwap:\t 0 kB\n");
    expect(resident.anon_bytes == 2048 * 1024 && resident.file_bytes == 1024 * 1024, "RssAnon and RssFile in bytes");
    expect(parse_resident_memory("Name:\tx\n").anon_bytes == 0, "missing RSS lines give zeros");
    const PhaseMajorFaults split = split_major_faults(PageFaults{0, 5}, PageFaults{0, 9}, true, PageFaults{0, 12});
    expect(split.prefill == 4 && split.decode == 3, "prefill and decode split at the prefill mark");
    expect(counter_delta(5, 9) == 4 && counter_delta(9, 5) == 0 && counter_delta(7, 7) == 0, "counter_delta clamps backwards counters");
    std::puts("page-fault parsing tests passed");
    return 0;
}
