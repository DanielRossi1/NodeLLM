"""Host checks for stats_util.py: percentile rule, empty input, and atomic JSON writes (run from check-native.sh)."""
import json, math, sys, tempfile
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent))
from stats_util import percentile, summarize, write_json_atomic

assert percentile([1, 2, 3, 4, 5], 90) == 4.6
assert percentile([1, 2, 3, 4, 5], 50) == 3 and percentile([7], 99) == 7
assert math.isnan(percentile([], 50))
s = summarize([5, 1, 4, 2, 3])
assert s["median"] == 3 and s["min"] == 1 and s["max"] == 5 and s["n"] == 5 and s["p99"] == 4.96
assert summarize([]) == {"n": 0}
with tempfile.TemporaryDirectory() as tmp:
    target = Path(tmp) / "nested" / "deep" / "report.json"
    write_json_atomic(target, {"a": 1})
    assert json.loads(target.read_text()) == {"a": 1}
    write_json_atomic(target, {"a": 2})
    assert json.loads(target.read_text()) == {"a": 2}
    assert sorted(p.name for p in target.parent.iterdir()) == ["report.json"], "temporary file left behind"
    try:
        write_json_atomic(target, {"bad": float("nan")})
        raise AssertionError("NaN must be rejected")
    except ValueError:
        pass
    assert json.loads(target.read_text()) == {"a": 2}, "failed write must keep the previous report"
print("stats_util checks OK")
