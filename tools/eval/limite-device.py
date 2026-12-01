"""Limite 1B Violetto on the phone: Hub download, load, published greedy check, real question, restore.

Runs as the phone master through the app's own channel. Leaves the previously active model loaded.
"""
import json
from pathlib import Path
import sys
import time

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools/eval"))
from cdp import Page  # noqa: E402

REPOSITORY, REVISION = "Tdamre/limite-1b-violetto-GGUF-LiteRT", "24cae8a67a3d4186c679678be9240507064689d2"
FILE, SHA = "gguf/limite-1b-violetto-Q4_K_M.gguf", "e306eafbaa49e03b05adb1fa21211296833f8aa6cf2f7b717ca340a5cebd5fe7"
EXPECTED = json.loads((ROOT / ".tools/references/limite-tdamre/validation.json").read_text())["additional_cpu_smoke"]
page = Page([str(ROOT / ".tools/android-sdk/platform-tools/adb")] + sys.argv[1:], "nodellm.android", 9341)
page.evaluate((ROOT / "tools/eval/page.js").read_text())
call = "import('https://nodellm.local/native.js').then(n => n.request({m}, {p}, {b}, 120000)).then(r => [r.status, JSON.parse(r.body)])"
api = lambda method, path, body="": page.evaluate(call.format(m=json.dumps(method), p=json.dumps(path), b=json.dumps(body)))
report = {}


def wait(condition, seconds, what):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        value = condition()
        if value: return value
        time.sleep(2)
    raise TimeoutError(what)


def active():
    status, capabilities = api("GET", "/api/capabilities")
    return (capabilities.get("models") or [None])[0]


library = api("GET", "/api/admin/models")[1]
previous = library["active"]
existing = next((m for m in library["models"] if m["sha256"] == SHA), None)
try:
    if not existing:
        status, started = api("POST", "/api/admin/models/download", json.dumps({"repository": REPOSITORY, "revision": REVISION, "path": FILE}))
        assert status in (200, 202), started
        done = wait(lambda: (lambda d: d if d.get("state") in ("COMPLETED", "FAILED") else None)(api("GET", "/api/admin/models")[1]["download"]), 1800, "download")
        assert done["state"] == "COMPLETED", done
        existing = next(m for m in api("GET", "/api/admin/models")[1]["models"] if m["sha256"] == SHA)
    report["library"] = {"id": existing["id"], "bytes": existing["bytes"], "sha256": existing["sha256"], "architecture": existing["descriptor"]["architecture"]}
    status, loading = api("POST", f"/api/admin/models/{existing['id']}/load", "{}")
    assert status == 202, loading
    model = wait(lambda: (lambda m: m if m and m.get("descriptor", {}).get("architecture") == "limite" else None)(active()), 300, "load")
    report["capabilities"] = {key: model.get(key) for key in ("id", "contextSize", "tools", "fixedSystemPrompt", "prefilledReasoning")}
    greedy = page.evaluate("__nodellmEval.generate(%s)" % json.dumps({"prompt": "What is 2 + 2?", "parameters": {"maximumTokens": 16, "temperature": 0}}))
    report["validation"] = {"output": greedy.get("output"), "expectedPrefix": "<think>We need to answer the user's question: \"What is 2 +",
                            "outcome": greedy.get("outcome"), "promptTokens": (greedy.get("outcome") or {}).get("promptTokens"),
                            "publishedPromptTokens": 43, "error": greedy.get("error")}
    report["validation"]["matches"] = (greedy.get("output") or "").startswith(report["validation"]["expectedPrefix"])
    real = page.evaluate("__nodellmEval.generate(%s)" % json.dumps({"prompt": "Un rettangolo ha perimetro 30 cm e un lato di 6 cm. Qual è la sua area?",
                                                                    "parameters": {"maximumTokens": 1536, "temperature": 0}}))
    output = real.get("output") or ""
    report["question"] = {"answer": output[-600:], "outcome": real.get("outcome"), "seconds": round((real.get("totalMs") or 0) / 1000, 1),
                          "boxed54": "\\boxed{54" in output.replace(" ", ""), "error": real.get("error")}
finally:
    if previous:
        api("POST", f"/api/admin/models/{previous}/load", "{}")
        try: report["restored"] = wait(lambda: (lambda m: m["id"] if m and m.get("descriptor", {}).get("architecture") != "limite" else None)(active()), 300, "restore")
        except TimeoutError: report["restored"] = False
    (ROOT / "build/eval-limite").mkdir(parents=True, exist_ok=True)
    (ROOT / "build/eval-limite/limite-device.json").write_text(json.dumps(report, ensure_ascii=False, indent=1))
    print(json.dumps(report, ensure_ascii=False, indent=1))
    page.close()
