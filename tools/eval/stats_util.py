"""Summary statistics and atomic JSON writes shared by the phone benchmarks (same percentile rule as llm-profiler)."""
import json, math, os, tempfile
from pathlib import Path


def percentile(sorted_values, p):
    """Linear interpolation between closest ranks, p in [0, 100]; NaN when empty."""
    if not sorted_values: return math.nan
    if len(sorted_values) == 1: return float(sorted_values[0])
    pos = p / 100 * (len(sorted_values) - 1)
    lo, hi = math.floor(pos), math.ceil(pos)
    return sorted_values[lo] + (sorted_values[hi] - sorted_values[lo]) * (pos - lo)


def summarize(values):
    """n, median (p50), p90, p99, min, max, mean; values are rounded to 2 decimals for the report."""
    s = sorted(values)
    if not s: return {"n": 0}
    r = lambda x: round(x, 2)
    return {"n": len(s), "median": r(percentile(s, 50)), "p90": r(percentile(s, 90)), "p99": r(percentile(s, 99)),
            "min": r(s[0]), "max": r(s[-1]), "mean": r(sum(s) / len(s))}


def write_json_atomic(path, data):
    """Creates the parent directory and replaces the file in one rename, so readers never see a partial report."""
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp = tempfile.mkstemp(dir=path.parent, prefix=path.name + ".", suffix=".tmp")
    try:
        with os.fdopen(fd, "w") as handle:
            json.dump(data, handle, indent=2, allow_nan=False)
            handle.write("\n")
        os.replace(tmp, path)
    except BaseException:
        if os.path.exists(tmp): os.unlink(tmp)
        raise
