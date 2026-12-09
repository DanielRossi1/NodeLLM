#pragma once
// Process page-fault counters (Linux and Android /proc/self/stat) and resident memory (/proc/self/status).
// Zeros when unreadable: telemetry never fails a decode.
#include <cstdint>
#include <string>

struct PageFaults {
    uint64_t minor = 0; // faults served without I/O (page cache hit, zero page)
    uint64_t major = 0; // faults that waited for storage (page cache miss): the cost of expert mapping
};

/** Parses the minflt (field 10) and majflt (field 12) of a /proc/<pid>/stat line; the command name may hold spaces. */
PageFaults parse_page_faults(const std::string &stat_line);
PageFaults read_page_faults();

/** [to] - [from] clamped at zero: a counter that went backwards (reset, unreadable /proc) never underflows. */
uint64_t counter_delta(uint64_t from, uint64_t to);

/** RssFile and RssAnon of /proc/self/status, in bytes. File pages can be evicted and read again; anonymous pages cannot. */
struct ResidentMemory {
    uint64_t file_bytes = 0;
    uint64_t anon_bytes = 0;
};
ResidentMemory parse_resident_memory(const std::string &status_text);
ResidentMemory read_resident_memory();

/** Major faults of one generation split at the end of prefill: [prefill] runs from the end of the prefix plan,
 *  [decode] from the end of prefill. The restore is the rest of the whole-request total. */
struct PhaseMajorFaults {
    uint64_t prefill = 0;
    uint64_t decode = 0;
};
/** [prefill_finished] false (cancelled or failed during prefill): every fault after the plan counts as prefill. */
PhaseMajorFaults split_major_faults(const PageFaults &planned, const PageFaults &prefilled, bool prefill_finished,
                                    const PageFaults &ended);
