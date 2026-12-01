"""Fixed prompts against the model loaded on the phone, through the app's own master channel.

Needs the debug app open and unlocked. Exports no key and changes no setting: jobs run as the
phone master; code answers run in the app's QuickJS sandbox. Not a benchmark: one sample per case.
"""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tools/eval"))
from cdp import Page  # noqa: E402
from checks import code_block, score, split_reasoning  # noqa: E402

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--serial")
parser.add_argument("--only", help="Comma-separated case ids")
parser.add_argument("--report-dir", default=str(ROOT / "build/model-eval"))
parser.add_argument("--port", type=int, default=9333)
args = parser.parse_args()
adb_path = ROOT / ".tools/android-sdk/platform-tools/adb"
adb = [str(adb_path) if adb_path.exists() else "adb"] + (["-s", args.serial] if args.serial else [])
cases = json.loads((ROOT / "tools/eval/cases.json").read_text())
if args.only:
    cases = [case for case in cases if case["id"] in args.only.split(",")]
report_dir = Path(args.report_dir)
report_dir.mkdir(parents=True, exist_ok=True)


def needle_prompt():
    topics = ["la storia dei porti del Mediterraneo", "la coltivazione dell'olivo", "i mulini ad acqua", "le rotte dei mercanti",
              "la manutenzione dei ponti in pietra", "l'allevamento delle api", "la tessitura della lana", "le fiere di paese"]
    sentences = [f"Capitolo {index + 1}: questo paragrafo parla de{'' if topic.startswith('l') else ' '}{topic}, con dettagli "
                 f"su attrezzi, stagioni e abitudini delle persone che ci lavoravano ogni giorno." for index, topic in
                 enumerate(topics * 3)]
    sentences.insert(12, "Nota importante: il codice segreto della cassaforte è 4719.")
    return " ".join(sentences) + "\n\nDomanda: qual è il codice segreto della cassaforte? Rispondi solo con il codice."


def body(case):
    content = {"messages": case["messages"]} if "messages" in case else {"prompt": needle_prompt() if case.get("needle") else case["prompt"]}
    return {**content, "parameters": {"maximumTokens": 384, "temperature": 0.2, **case.get("parameters", {})}}


def run_case(page, case):
    if case.get("endpoint") == "completions":
        reply = page.evaluate(f"__nodellmEval.complete({json.dumps({'messages': case['messages'], 'max_tokens': 256})})")
        text = (((reply.get("body") or {}).get("choices") or [{}])[0].get("message") or {}).get("content") or json.dumps(reply.get("body"))
        return {"status": reply["status"], "output": text, "totalMs": reply["totalMs"]}
    request = body(case)
    result = page.evaluate(f"__nodellmEval.generate({json.dumps(request)})")
    if case["check"]["type"] == "repeatable":
        result["repeat"] = split_reasoning(page.evaluate(f"__nodellmEval.generate({json.dumps(request)})")["output"])[1]
    return result


def write_atomic(path, text):
    temporary = path.with_suffix(path.suffix + ".partial")
    temporary.write_text(text)
    os.replace(temporary, path)


page = Page(adb, "nodellm.android", args.port)
try:
    page.evaluate((ROOT / "tools/eval/page.js").read_text())
    node = page.evaluate("import('https://nodellm.local/native.js').then(n => n.request('GET', '/api/capabilities')).then(r => JSON.parse(r.body))")
    results = []
    for case in cases:
        started = time.monotonic()
        try:
            result = run_case(page, case)
        except Exception as error:  # Recorded as a failure, the run continues.
            result = {"error": str(error)}
        reasoning, answer = split_reasoning(result.get("output") or "")
        if case["check"]["type"] == "js" and code_block(answer):
            result["execution"] = page.evaluate(f"__nodellmEval.execute({json.dumps(code_block(answer) + chr(10) + case['check']['tests'])})")
        passed, reason = (False, str(result["error"])) if result.get("error") else score(case["check"], answer, result)
        outcome = result.get("outcome") or {}
        decode = result.get("totalMs", 0) - (result.get("firstMs") or 0)
        entry = {"id": case["id"], "category": case["category"], "passed": passed, "reason": reason, "answer": answer,
                 "reasoningChars": len(reasoning), "outcome": outcome, "firstTokenMs": result.get("firstMs"),
                 "totalMs": result.get("totalMs"), "wallSeconds": round(time.monotonic() - started, 1),
                 "decodeTokensPerSecond": round(outcome["completionTokens"] / (decode / 1000), 2)
                 if outcome.get("completionTokens") and decode > 0 else None, "parameters": case.get("parameters", {})}
        results.append(entry)
        print(f"{case['id']:<16} {str(passed):<5} {reason[:70]}", flush=True)
        write_atomic(report_dir / "report.json", json.dumps({"model": node.get("models"), "results": results}, ensure_ascii=False, indent=1))
finally:
    page.close()
