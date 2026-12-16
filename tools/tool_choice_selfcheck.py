"""Self-check for tool_choice_eval.py: data contract, scoring, replay, live client on a loopback fake server (no external network)."""
import json
import os
import tempfile
import threading
from collections import Counter
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

import tool_choice_eval as ev
from tool_choice_live import build_payload, run_live
from tool_choice_score import CLASSES, decision, report, score

REQUIRED_TOOL = {"search": "web.search", "fetch": "web.fetch", "ask": "user.ask", "compute": ("code.run", "math.calc")}


class Checks:
    def __init__(self):
        self.passed, self.failures = 0, []

    def check(self, name, condition):
        self.passed, self.failures = self.passed + bool(condition), self.failures + ([] if condition else [name])


def check_data(c, data):
    cases = data["cases"]
    c.check("at least 48 cases", len(cases) >= 48)
    ids = [case["id"] for case in cases]
    c.check("unique ids", len(ids) == len(set(ids)))
    share_it = sum(case["lang"] == "it" for case in cases) / len(cases)
    c.check("Italian and English about half each", 0.4 <= share_it <= 0.6)
    counts = Counter(case["expected"] for case in cases)
    c.check("every class has at least 5 expected cases", all(counts[name] >= 5 for name in CLASSES))
    for case in cases:
        c.check(f"{case['id']} classes and final user turn valid", case["expected"] in case["acceptable"] and set(case["acceptable"]) <= set(CLASSES) and case["turns"][-1]["role"] == "user")
        for cls in case["acceptable"]:
            if cls in REQUIRED_TOOL:
                names = REQUIRED_TOOL[cls] if isinstance(REQUIRED_TOOL[cls], tuple) else (REQUIRED_TOOL[cls],)
                c.check(f"{case['id']} offers one of {names} for {cls}", any(name in case["tools"] for name in names))
    for variant in ("current", "proposed"):
        schemas = data["schemas"][variant]
        for name in ("web.search", "web.fetch", "user.ask", "code.run", "math.calc", "skills.read"):
            c.check(f"{variant} schema {name} present", name in schemas and bool(schemas[name]["description"]))
        for case in cases:
            c.check(f"{variant} schemas cover every case tool", all(tool in schemas for case in cases for tool in case["tools"]))


def check_scoring(c, data):
    cases = data["cases"]
    c.check("decision: search after a read guide", decision({"calls": ["skills.read", "web.search"]}) == "search")
    c.check("decision: text only is answer", decision({"calls": [], "text_chars": 5}) == "answer")
    c.check("decision: runner error", decision({"calls": [], "error": "boom"}) == "error")
    oracle = score(cases, ev.stub_records(cases, "oracle"))
    c.check("oracle scores 1.0", oracle["accuracy"] == 1.0 and oracle["missing"] == 0)
    answers = sum("answer" in case["acceptable"] for case in cases)
    always = score(cases, ev.stub_records(cases, "always-answer"))
    c.check("always-answer accuracy equals answer-acceptable share", always["correct"] == answers)
    c.check("confusion rows sum to expected counts", all(sum(row.values()) == oracle["per_class"][name]["expected"]
                                                         for name, row in always["confusion"].items()))
    empty = score(cases, [])
    c.check("no records: all missing", empty["missing"] == len(cases) and empty["correct"] == 0)
    c.check("report includes confusion matrix", "confusion" in report(oracle))


def check_replay(c):
    with tempfile.TemporaryDirectory(dir=os.environ.get("TMPDIR")) as folder:
        out = Path(folder) / "run.json"
        c.check("stub run exits 0", ev.main(["--stub", "oracle", "--out", str(out)]) == 0)
        c.check("replay of stored run exits 0", ev.main(["--replay", str(out)]) == 0)
        c.check("low accuracy threshold fails", ev.main(["--stub", "always-answer", "--min-accuracy", "0.99"]) == 1)
        saved = json.loads(out.read_text(encoding="utf-8"))
        c.check("results keep provenance and summary", saved["provenance"]["mode"] == "stub" and saved["summary"]["accuracy"] == 1.0)


def check_live_guard(c):
    saved = {key: os.environ.pop(key, None) for key in ("TOOL_EVAL_BASE_URL", "TOOL_EVAL_MODEL")}
    try:
        try:
            ev.main(["--live"])
            c.check("live without endpoint is refused", False)
        except SystemExit as stop:
            c.check("live without endpoint is refused", isinstance(stop.code, str) and "TOOL_EVAL_BASE_URL" in stop.code)
    finally:
        for key, value in saved.items():
            if value is not None:
                os.environ[key] = value


class FakeEndpoint(BaseHTTPRequestHandler):
    seen = []

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])).decode("utf-8"))
        FakeEndpoint.seen.append((body, self.headers.get("Authorization")))
        last = body["messages"][-1]["content"]
        message = {"content": "Ciao!"}
        if body.get("tools") and "https://" in last:
            message = {"content": None, "tool_calls": [{"function": {"name": "web.fetch", "arguments": "{}"}}]}
        payload = json.dumps({"choices": [{"message": message}]}).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def log_message(self, *args):
        pass


def check_live_client(c, data):
    server = HTTPServer(("127.0.0.1", 0), FakeEndpoint)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        base = f"http://127.0.0.1:{server.server_address[1]}/v1"
        cases = [case for case in data["cases"] if case["id"] in ("f01-gpl-url", "n02-how-are-you")]
        records = run_live(cases, base, "fake-model", "test-key", "SYSTEM", data["schemas"]["current"])
        by_id = {record["id"]: record for record in records}
        c.check("live client reads a tool call", by_id["f01-gpl-url"]["calls"] == ["web.fetch"] and by_id["f01-gpl-url"]["error"] is None)
        c.check("live client reads plain text", by_id["n02-how-are-you"]["calls"] == [] and by_id["n02-how-are-you"]["text_chars"] == 5)
        body, auth = FakeEndpoint.seen[0]
        c.check("payload offers only the case tools", [t["function"]["name"] for t in body["tools"]] == ["skills.read", "user.ask", "web.search", "web.fetch"])
        c.check("payload is deterministic and carries the system text", body["temperature"] == 0 and body["messages"][0] == {"role": "system", "content": "SYSTEM"})
        c.check("bearer key sent when set", auth == "Bearer test-key")
        bare = {"id": "bare", "turns": [{"role": "user", "content": "Ciao"}], "tools": []}
        plain = build_payload(bare, "m", "", data["schemas"]["current"])
        c.check("no tools key when none are offered", "tools" not in plain and plain["messages"] == [{"role": "user", "content": "Ciao"}])
    finally:
        server.shutdown()
        server.server_close()
    closed = HTTPServer(("127.0.0.1", 0), FakeEndpoint)
    port = closed.server_address[1]
    closed.server_close()
    failed = run_live(cases[:1], f"http://127.0.0.1:{port}/v1", "m", "", "", data["schemas"]["current"], timeout_s=2)
    c.check("unreachable endpoint becomes an error record", failed[0]["error"] is not None and failed[0]["calls"] == [])


def run_self_check():
    c = Checks()
    data = ev.load_data()
    check_data(c, data)
    check_scoring(c, data)
    check_replay(c)
    check_live_guard(c)
    check_live_client(c, data)
    if c.failures:
        print("tool_choice_selfcheck: FAIL " + ", ".join(c.failures[:20]))
        return 1
    print(f"tool_choice_selfcheck: PASS ({c.passed} checks)")
    return 0
