"""Automatic scoring of model answers. Each check returns (passed or None for manual, reason)."""
import json
import re

THINK_END = re.compile(r"</think>", re.IGNORECASE)


def split_reasoning(text):
    """Returns (reasoning, answer). Templates may prefill the opening tag, so only the end marker is required."""
    parts = THINK_END.split(text)
    if len(parts) > 1:
        return "".join(parts[:-1]).replace("<think>", "").strip(), parts[-1].strip()
    if text.lstrip().lower().startswith("<think>"):
        return text.strip()[7:].strip(), ""  # Budget ended inside the reasoning: there is no answer.
    return "", text.strip()


def words(text):
    return len(re.findall(r"\w+", text))


def numbers(text):
    return [float(value.replace(",", ".")) for value in re.findall(r"-?\d+(?:[.,]\d+)?", text.replace("€", " "))]


def code_block(text):
    blocks = re.findall(r"```(?:js|javascript)?\s*\n(.*?)```", text, re.DOTALL | re.IGNORECASE)
    return blocks[0] if blocks else (text if "function" in text or "=>" in text else None)


def score(check, answer, extra):
    kind = check["type"]
    lowered = answer.lower()
    if kind == "manual":
        return None, check.get("note", "Valutazione manuale")
    if kind == "contains":
        missing = [value for value in check.get("all", []) if value.lower() not in lowered]
        any_ok = not check.get("any") or any(value.lower() in lowered for value in check["any"])
        too_long = check.get("maxWords") and words(answer) > check["maxWords"]
        if missing or not any_ok or too_long:
            return False, f"mancano {missing}" if missing else ("nessuna parola chiave attesa" if not any_ok else f"{words(answer)} parole")
        return True, "ok"
    if kind == "number":
        found = numbers(re.split(r"risposta\s*:", answer, flags=re.IGNORECASE)[-1]) or numbers(answer)
        if not found:
            return False, "nessun numero"
        return abs(found[-1] - check["value"]) < 1e-6, f"ultimo numero {found[-1]:g}"
    if kind == "json":
        match = re.search(r"\{.*\}", answer, re.DOTALL)
        try:
            data = json.loads(match.group(0)) if match else None
        except ValueError:
            return False, "JSON non valido"
        if data != check["equals"]:
            return False, f"ottenuto {data}"
        return True, "ok"
    if kind in ("bullets", "lines"):
        lines = [line for line in answer.splitlines() if line.strip()]
        if kind == "bullets":
            lines = [line for line in lines if re.match(r"\s*([-*•]|\d+[.)])\s+", line)]
        return len(lines) == check["count"], f"{len(lines)} righe"
    if kind == "js":
        run = extra.get("execution") or {}
        output = json.dumps(run.get("result"), ensure_ascii=False)
        return run.get("state") == "COMPLETED" and "OK" in output and "failed\": true" not in output, \
            f"sandbox {run.get('state')}: {output[:160]}"
    if kind == "repeatable":
        return extra.get("repeat") == answer, "identico al secondo tentativo" if extra.get("repeat") == answer else "diverso"
    if kind == "length":
        outcome = extra.get("outcome") or {}
        tokens = outcome.get("completionTokens")
        return outcome.get("reason") == "LENGTH" and tokens is not None and tokens <= check["maximum"], f"{outcome}"
    raise ValueError(f"Unknown check {kind}")
