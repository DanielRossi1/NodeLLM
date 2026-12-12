"""Exercise the real JVM HTTP adapter; no model output is simulated."""
import json
from pathlib import Path
import subprocess
import sys
import time
import urllib.error
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
STATE = ROOT / "build" / "http-check"
(STATE / "web").mkdir(parents=True, exist_ok=True)
(STATE / "web" / "index.html").write_text("<!doctype html><title>NodeLLM</title>")
for license_file in (ROOT / "web/licenses").glob("*.txt"):
    target = STATE / "web/licenses" / license_file.name
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_bytes(license_file.read_bytes())
for name in ("workspace-integrity.js", "workspace-integrity.css"):
    (STATE / "web" / name).write_bytes((ROOT / "web" / name).read_bytes())
process = subprocess.Popen(
    ["java", f"-Djava.io.tmpdir={ROOT / 'build/tmp'}", "-cp", sys.argv[1],
     "nodellm.host.DevServerKt", "--root", str(STATE)], cwd=ROOT,
    stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
)

try:
    deadline = time.monotonic() + 20
    address_file = STATE / "build" / "dev-address"
    while not address_file.exists():
        if process.poll() is not None:
            raise AssertionError(process.communicate())
        if time.monotonic() >= deadline:
            raise AssertionError("Server startup timed out")
        time.sleep(0.05)
    address = address_file.read_text()
    key_path = STATE / "build" / "dev-user-key"
    key = key_path.read_text()
    assert key_path.stat().st_mode & 0o777 == 0o600

    def request(path, method="GET", body=None, authenticated=False, headers=None):
        merged = {"Content-Type": "application/json", **(headers or {})}
        if authenticated:
            merged["Authorization"] = f"Bearer {key}"
        payload = None if body is None else body if isinstance(body, bytes) else json.dumps(body).encode()
        query = urllib.request.Request(address + path, data=payload, headers=merged, method=method)
        try:
            response = urllib.request.urlopen(query, timeout=5)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            return response.status, response.read(), response.headers

    assert request("/health")[0] == 200
    for name, media in (("workspace-integrity.js", "text/javascript"), ("workspace-integrity.css", "text/css")):
        status, payload, headers = request("/" + name)
        assert status == 200 and payload == (ROOT / "web" / name).read_bytes()
        assert headers["Content-Type"].startswith(media) and headers["X-Content-Type-Options"] == "nosniff"
        assert "default-src 'self'" in headers["Content-Security-Policy"]
    assert request("/api/session")[0] == 401
    assert request("/api/status")[0] == 401
    assert request("/api/status", authenticated=True)[0] == 403
    assert request("/api/status", "POST", {}, True)[0] == 403
    assert request("/api/admin/clients", authenticated=True)[0] == 403
    assert request("/api/admin/queue", authenticated=True)[0] == 403
    caps = json.loads(request("/api/capabilities", authenticated=True)[1])
    assert "node" not in caps
    assert request("/api/profile", "PATCH", {"thinkingEffort":"high"}, True)[0] == 200
    assert json.loads(request("/api/profile", authenticated=True)[1])["thinkingEffort"] == "high"
    chat = json.loads(request("/api/chats", "POST", {"title":"Test", "messages":[{"type":"user","text":"hello"}]}, True)[1])
    assert request("/api/chats/"+chat["id"], authenticated=True)[0] == 200
    assert request("/api/chats/"+chat["id"], "DELETE", authenticated=True)[0] == 200
    assert request("/api/projects")[0] == 401
    for stale in json.loads(request("/api/projects",authenticated=True)[1])["projects"]:
        if stale["title"]=="HTTP coding fixture":assert request("/api/projects/"+stale["id"],"DELETE",authenticated=True)[0]==200
    status,payload,_=request("/api/projects","POST",{"title":"HTTP coding fixture"},True);assert status==201
    project=json.loads(payload)["id"];base="/api/projects/"+project
    assert request(base+"/files/write","POST",{"path":"src/main.js","content":"print(42)","expectedVersion":0},True)[0]==200
    assert request(base+"/files/write","POST",{"path":"src/main.js","content":"overwrite","expectedVersion":0},True)[0]==409
    assert request(base+"/files/write","POST",{"path":"../escape","content":"x","expectedVersion":0},True)[0]==400
    assert request(base+"/files/write","POST",{"path":"big","content":"x"*262145,"expectedVersion":0},True)[0]==413
    assert json.loads(request(base+"/files/read","POST",{"path":"src/main.js"},True)[1])["content"]=="print(42)"
    assert request(base,"DELETE",authenticated=True)[0]==200
    assert request("/api/admin/model", "POST", {"model": "forged"}, True)[0] == 403
    status, payload, _ = request("/api/session", authenticated=True)
    assert status == 200 and json.loads(payload)["role"] == "USER"
    assert request("/api/admin/settings", authenticated=True)[0] == 403
    assert request("/api/session", authenticated=True, headers={"Origin": "https://evil.example"})[0] == 403
    assert request("/api/session", authenticated=True, headers={"Host": "evil.example"})[0] == 403
    assert request("/api/session", headers={"Authorization": "Bearer invalid"})[0] == 401
    assert request("/api/jobs", "POST", {"prompt": "hello"}, True)[0] == 503
    for invalid in ({"prompt": ""}, {"prompt": 2}, {"prompt": "hi", "priority": 100},
                    {"prompt": "hi", "parameters": {"temperature": "0.7"}},
                    {"prompt": "hi", "parameters": {"maximumTokens": 1.5}},
                    {"prompt": "hi", "parameters": {"topP": 0}},
                    {"prompt": "hi", "parameters": {"maximumTokens": 2000000}}):
        assert request("/api/jobs", "POST", invalid, True)[0] == 400, invalid
    assert request("/api/jobs", "POST", b"x" * 65537, True)[0] == 413
    assert request("/api/jobs", "POST", {}, True, {"Content-Type": "text/plain"})[0] == 415
    status, payload, _ = request("/api/jobs", authenticated=True)
    assert status == 200 and json.loads(payload)["jobs"] == []
    assert request("/../README.md")[0] == 404
    status, _, headers = request("/")
    assert status == 200 and "script-src 'self'" in headers["Content-Security-Policy"]
    for license_file in (ROOT / "web/licenses").glob("*.txt"):
        status, payload, headers = request("/licenses/" + license_file.name)
        assert status == 200 and payload == license_file.read_bytes(), license_file.name
        assert headers["Content-Type"].startswith("text/plain"), license_file.name
        assert headers["X-Content-Type-Options"] == "nosniff"
    assert request("/v1/chat/completions", "POST", {}, True)[0] == 400
    completion = {"model": "missing", "messages": [{"role": "user", "content": "hello"}]}
    assert request("/v1/chat/completions", "POST", completion, True)[0] == 503
    assert request("/v1/chat/completions", "GET", authenticated=True)[0] == 405
    assert request("/api/jobs", "POST", b'{"prompt":"\xff"}', True)[0] == 400
    chunk_path = "/api/attachments/00000000-0000-0000-0000-000000000000/content/0"
    assert request(chunk_path, "PUT", {"base64": "A" * (96 * 1024)}, True)[0] not in (400, 413), "96 KiB chunk must reach the route"
    assert request(chunk_path, "PUT", {"base64": "A" * (200 * 1024)}, True)[0] == 413, "200 KiB chunk must be 413"
    assert request(chunk_path, "PUT", {"base64": "A" * (200 * 1024)})[0] == 401, "authentication precedes the body read"
    raw = {"Content-Type": "application/octet-stream"}
    assert request(chunk_path, "PUT", b"A" * (1 << 20), True, raw)[0] not in (400, 413), "1 MiB raw chunk must reach the route"
    assert request(chunk_path, "PUT", b"A" * ((1 << 20) + 1), True, raw)[0] == 413, "1 MiB + 1 raw chunk must be 413"
    # MCP facade: only the ALLOWed host tool is listed; interactive, DENY and unknown tools stay blocked.
    assert request("/mcp", "POST", {"jsonrpc": "2.0", "id": 1, "method": "tools/list"})[0] == 401
    mcp_tools = json.loads(request("/mcp", "POST", {"jsonrpc": "2.0", "id": 1, "method": "tools/list"}, True)[1])["result"]["tools"]
    assert [tool["name"] for tool in mcp_tools] == ["skills.read"]
    for blocked_tool in ("user.ask", "data.csv", "no.such.tool"):
        payload = json.loads(request("/mcp", "POST", {"jsonrpc": "2.0", "id": 2, "method": "tools/call", "params": {"name": blocked_tool, "arguments": {}}}, True)[1])
        assert "error" in payload, blocked_tool
    throttled = [headers for status, _, headers in (request("/api/session", authenticated=True) for _ in range(80)) if status == 429]
    assert throttled and int(throttled[0]["Retry-After"]) >= 1, "429 must carry Retry-After"
    print("HTTP checks passed: authentication, isolation, validation, limits, CSP, unavailable runtime, license text and workspace integrity routes")
finally:
    process.terminate()
    try:
        process.communicate(timeout=5)
    except subprocess.TimeoutExpired:
        process.kill()
        process.communicate()
