"""Live runner for tool_choice_eval.py: one first-step chat/completions request per case, with the case's tools offered.

Standard library only. The endpoint is a chat-completions-compatible server the owner starts; nothing here is contacted unless the CLI
runs with --live and the environment names a base URL. Only the first model step is recorded (no tool results are returned),
so the record is the model's first decision, not a full conversation.
"""
import json
import urllib.request


def build_payload(case, model, system_text, schemas, max_tokens=512):
    messages = [{"role": "system", "content": system_text}] if system_text else []
    messages += case["turns"]
    tools = [{"type": "function", "function": {"name": name, "description": schemas[name]["description"],
                                              "parameters": schemas[name]["parameters"]}}
             for name in case["tools"] if name in schemas]
    payload = {"model": model, "messages": messages, "temperature": 0, "max_tokens": max_tokens, "stream": False}
    if tools:
        payload.update({"tools": tools, "tool_choice": "auto"})
    return payload


def parse_response(body):
    """Tool names in call order and the text length of the first choice; the server's own error shape raises."""
    message = body["choices"][0]["message"]
    calls = [call["function"]["name"] for call in (message.get("tool_calls") or [])]
    text = message.get("content") or ""
    return calls, len(text)


def ask_endpoint(base_url, api_key, payload, timeout_s):
    url = base_url.rstrip("/") + "/chat/completions"
    headers = {"Content-Type": "application/json"}
    if api_key:
        headers["Authorization"] = "Bearer " + api_key
    request = urllib.request.Request(url, data=json.dumps(payload).encode("utf-8"), headers=headers, method="POST")
    with urllib.request.urlopen(request, timeout=timeout_s) as response:
        return json.loads(response.read().decode("utf-8"))


def run_live(cases, base_url, model, api_key, system_text, schemas, timeout_s=120.0):
    """Records for every case; a failed request becomes an error record, so one bad case never ends the run."""
    records = []
    for case in cases:
        try:
            calls, text_chars = parse_response(ask_endpoint(base_url, api_key, build_payload(case, model, system_text, schemas), timeout_s))
            records.append({"id": case["id"], "calls": calls, "text_chars": text_chars, "error": None})
        except Exception as error:  # the runner records the failure; the case scores as error
            records.append({"id": case["id"], "calls": [], "text_chars": 0, "error": type(error).__name__ + ": " + str(error)[:200]})
    return records

