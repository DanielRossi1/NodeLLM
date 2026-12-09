#!/usr/bin/env python3 -I
"""Turns batch-cost-llama output (one or more files, several rounds/variants per file) into the verify-cost table.

Usage: verify-cost-table.py FILE... [--ratio-to LABEL]

The files are the output of build/x10/p-kernels/cost.sh (lines "== round R <variant>" followed by the lines
"N= 5  median 114.8 ms ..." of native/ batch-cost-llama). For every variant the median over rounds of the median
latency is taken per width, then printed in ms and as cost relative to one row, together with the string for
NODELLM_BATCH_COST ("rows:ratio,...", read by native/draft-policy.hpp BatchCostModel::parse) and the N=5 / N=4 ratio.
"""
import re
import statistics
import sys
from collections import defaultdict


def parse(paths):
    cost = defaultdict(lambda: defaultdict(list))  # variant -> rows -> [median ms per round]
    variant = None
    for path in paths:
        with open(path, encoding="utf-8") as handle:
            for line in handle:
                head = re.match(r"== round \d+ (\S+)", line)
                if head:
                    variant = head.group(1)
                    continue
                row = re.match(r"N=\s*(\d+)\s+median\s+([\d.]+) ms", line)
                if row and variant:
                    cost[variant][int(row.group(1))].append(float(row.group(2)))
    return cost


def main(argv):
    ratio_to = None
    if "--ratio-to" in argv:
        at = argv.index("--ratio-to")
        ratio_to = argv[at + 1]
        del argv[at:at + 2]
    if not argv:
        print(__doc__)
        return 2
    cost = parse(argv)
    if not cost:
        print("no measurements found")
        return 1
    widths = sorted({n for rows in cost.values() for n in rows})
    median = {v: {n: statistics.median(x) for n, x in rows.items()} for v, rows in cost.items()}
    print("variant".ljust(24) + "".join(f"{n:>8}" for n in widths) + "   (median ms)")
    for variant, rows in median.items():
        print(variant.ljust(24) + "".join(f"{rows[n]:8.1f}" if n in rows else " " * 8 for n in widths))
    for variant, rows in median.items():
        if 1 not in rows:
            continue
        ratios = {n: rows[n] / rows[1] for n in widths if n in rows}
        print(f"\n{variant}: cost relative to one row")
        print("  " + " ".join(f"{n}:{ratios[n]:.2f}" for n in widths if n in ratios))
        if 4 in ratios and 5 in ratios:
            print(f"  N=5 / N=4 = {rows[5] / rows[4]:.3f}")
        print("  NODELLM_BATCH_COST=" + ",".join(f"{n}:{ratios[n]:.2f}" for n in widths if n in ratios))
    if ratio_to and ratio_to in median:
        print(f"\nspeed-up vs {ratio_to} (time ratio, >1 = faster)")
        for variant, rows in median.items():
            if variant != ratio_to:
                print("  " + variant.ljust(22) + " ".join(f"{n}:{median[ratio_to][n] / rows[n]:.2f}" for n in widths if n in rows and n in median[ratio_to]))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
