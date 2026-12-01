"""Prefill and decode on the phone's production path (app master channel, /api/jobs, real presets).

For each model and thread count: preset set, model loaded, 2 warm-up and 5 measured requests with a fixed
~600-token prompt, temperature 0, 128 output tokens. Restores every preset and the active model afterwards.
Not a quality test. Usage: perf-bench.py LABEL [model-sha256 ...]
"""
import json, os, statistics, sys, time
from pathlib import Path
ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools/eval"))
from cdp import Page  # noqa: E402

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
        if (status.get("thermalStatus") or 0) <= 1 and (status.get("batteryTemperatureC") or 99) <= limit_c: return status, True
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


library = api("GET", "/api/admin/models")[1]
previous = library["active"]
models = [m for m in library["models"] if not wanted or m["sha256"] in wanted]
report = {"label": label, "runtime": api("GET", "/api/status")[1].get("runtime"), "blocks": []}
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
                samples = []
                for iteration in range(7):
                    r = page.evaluate("__nodellmEval.generate(%s)" % json.dumps({"prompt": PROMPT, "parameters": {"maximumTokens": 128, "temperature": 0, "thinkingEffort": "low"}}))
                    out = r["outcome"]; first, total = r["firstMs"] / 1000, r["totalMs"] / 1000
                    if iteration >= 2:
                        samples.append({"promptTokens": out["promptTokens"], "completionTokens": out["completionTokens"],
                                        "prefillTokensPerSecond": out["promptTokens"] / first,
                                        "decodeTokensPerSecond": (out["completionTokens"] - 1) / max(total - first, 1e-6), "firstSeconds": first, "totalSeconds": total})
                def stats(key):
                    values = sorted(s[key] for s in samples)
                    return {"median": round(statistics.median(values), 2), "p90": round(values[min(len(values) - 1, int(0.9 * len(values)))], 2)}
                after = api("GET", "/api/status")[1]
                block = {"model": model["descriptor"]["name"], "architecture": model["descriptor"]["architecture"], "threads": threads,
                         "batteryC": status.get("batteryTemperatureC"), "thermalStatus": status.get("thermalStatus"), "cooled": cooled,
                         "batteryAfterC": after.get("batteryTemperatureC"), "thermalAfter": after.get("thermalStatus"),
                         "prefill": stats("prefillTokensPerSecond"), "decode": stats("decodeTokensPerSecond"),
                         "promptTokens": samples[0]["promptTokens"], "outputTokens": [s["completionTokens"] for s in samples]}
                report["blocks"].append(block); print(json.dumps(block), flush=True)
        finally:
            api("PUT", f"/api/admin/models/{model['id']}/preset", json.dumps(original))
finally:
    if previous:
        api("POST", f"/api/admin/models/{previous}/load", "{}")
        try: wait_active(previous)
        except Exception as error: report["restoreError"] = str(error)
    out = ROOT / f"build/eval-p3run/bench-{label}.json"
    out.write_text(json.dumps(report, indent=1)); page.close()
