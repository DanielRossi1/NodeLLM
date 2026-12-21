"""Prefill and decode on the phone's production path (app master channel, /api/jobs, real presets).

For each model and thread count: preset set, model loaded, 2 warm-up and 5 measured requests with a fixed
~600-token prompt, temperature 0, 128 output tokens. Restores every preset and the active model afterwards.
Rates come from the runtime's own timings (outcome.timings.prefillMs / decodeMs) when present; the browser
first-token time is kept separately as a fallback and is not mixed into the native rates.
A block whose thermal gate (status <= 1, battery <= 32.5 C before the run) does not pass is recorded as skipped.
Not a quality test. Usage (serialise with the phone lock):
  flock build/gpu-bench/phone.lock python3 -I tools/eval/perf-bench.py LABEL [model-sha256 ...]
"""
import json, os, sys, time
from pathlib import Path
ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools/eval"))
from cdp import Page  # noqa: E402
from stats_util import summarize, write_json_atomic  # noqa: E402

label, wanted = sys.argv[1], set(sys.argv[2:])
page = Page([str(ROOT / ".tools/android-sdk/platform-tools/adb")], "nodellm.android", 9344)
page.evaluate((ROOT / "tools/eval/page.js").read_text())
call = "import('https://nodellm.local/native.js').then(n => n.request({m}, {p}, {b}, 120000)).then(r => [r.status, JSON.parse(r.body)])"
api = lambda method, path, body="": page.evaluate(call.format(m=json.dumps(method), p=json.dumps(path), b=json.dumps(body)))
TEXT = ("The history of mills shows how communities turned rivers into power for grinding grain, sawing wood and "
        "pressing oil, and how each village adapted the design to local water, stone and seasons. ") * 14
PROMPT = TEXT + "\nSummarize the passage above in one sentence."


def cool_down(limit_c=32.5, seconds=900):
    """Thermal status and battery temperature are confounders: start each block from a cool phone."""
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        status = api("GET", "/api/status")[1]
        battery = status.get("batteryTemperatureC")  # null = sensor unreadable: unknown, so only the thermal status gates the wait
        if (status.get("thermalStatus") or 0) <= 1 and (battery is None or battery <= limit_c): return status, True
        time.sleep(15)
    return api("GET", "/api/status")[1], False


def wait_active(model_id, seconds=300):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        library = api("GET", "/api/admin/models")[1]
        if library.get("active") == model_id and library.get("task", {}).get("state") == "READY": return
        if library.get("task", {}).get("state") == "FAILED": raise RuntimeError(library["task"])
        time.sleep(2)
    raise TimeoutError(model_id)


def measure(sample_outcome, first_ms, total_ms):
    """Native timings first; browser times only as an explicitly labelled fallback."""
    t = sample_outcome.get("timings") or {}
    prompt, completion = sample_outcome["promptTokens"], sample_outcome["completionTokens"]
    native = t.get("prefillMs", 0) > 0 and t.get("decodeMs", 0) > 0
    if native:
        prefill, decode = prompt * 1000 / t["prefillMs"], completion * 1000 / t["decodeMs"]
    else:
        prefill, decode = prompt / (first_ms / 1000), (completion - 1) / max((total_ms - first_ms) / 1000, 1e-6)
    return {"source": "native" if native else "browser", "prefillTokensPerSecond": prefill, "decodeTokensPerSecond": decode,
            "prefillMs": t.get("prefillMs"), "decodeMs": t.get("decodeMs"), "browserFirstMs": first_ms, "browserTotalMs": total_ms,
            "promptTokens": prompt, "completionTokens": completion}


library = api("GET", "/api/admin/models")[1]
previous = library["active"]
models = [m for m in library["models"] if not wanted or m["sha256"] in wanted]
report = {"label": label, "runtime": api("GET", "/api/status")[1].get("runtime"), "blocks": []}
out = ROOT / f"build/eval-p3run/bench-{label}.json"
try:
    for model in models:
        original = api("GET", f"/api/admin/models/{model['id']}/preset")[1]
        try:
            for threads in [int(value) for value in os.environ.get("THREADS", "2,4,6").split(",")]:
                preset = {**original, "threads": threads}
                assert api("PUT", f"/api/admin/models/{model['id']}/preset", json.dumps(preset))[0] == 200
                assert api("POST", f"/api/admin/models/{model['id']}/load", "{}")[0] == 202
                wait_active(model["id"])
                status, cooled = cool_down()
                base = {"model": model["descriptor"]["name"], "architecture": model["descriptor"]["architecture"],
                        "threads": threads, "batteryC": status.get("batteryTemperatureC"), "thermalStatus": status.get("thermalStatus")}
                if not cooled:
                    block = {**base, "skipped": "thermal gate not passed before the run"}
                else:
                    samples = []
                    for iteration in range(7):
                        r = page.evaluate("__nodellmEval.generate(%s)" % json.dumps({"prompt": PROMPT, "parameters": {"maximumTokens": 128, "temperature": 0, "thinkingEffort": "low"}}))
                        if iteration >= 2: samples.append(measure(r["outcome"], r["firstMs"], r["totalMs"]))
                    after = api("GET", "/api/status")[1]
                    block = {**base, "batteryAfterC": after.get("batteryTemperatureC"), "thermalAfter": after.get("thermalStatus"),
                             "prefill": summarize([s["prefillTokensPerSecond"] for s in samples]),
                             "decode": summarize([s["decodeTokensPerSecond"] for s in samples]),
                             "sources": sorted({s["source"] for s in samples}), "samples": samples}
                report["blocks"].append(block); print(json.dumps({k: v for k, v in block.items() if k != "samples"}), flush=True)
                write_json_atomic(out, report)
        finally:
            api("PUT", f"/api/admin/models/{model['id']}/preset", json.dumps(original))
finally:
    if previous:
        api("POST", f"/api/admin/models/{previous}/load", "{}")
        try: wait_active(previous)
        except Exception as error: report["restoreError"] = str(error)
    write_json_atomic(out, report); page.close()
