"""Real Firefox client against the phone; profile, logs and fixtures stay in this repository."""
import base64
import hashlib
import json
import os
from pathlib import Path
import socket
import ssl
import subprocess
import time
import urllib.request
import urllib.error
import sys
ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ROOT/'tools/eval'))
from browser_features import check as check_features
from browser_access import check as check_access
from browser_models import check as check_models
from browser_work import check as check_work
from browser_revision import check as check_revision
STATE = Path(os.environ.get("NODELLM_LAN_STATE",str(ROOT / "build/continuation"))) / "browser"
STATE.mkdir(parents=True, exist_ok=True)
(STATE / "report.json").unlink(missing_ok=True)
fixture = json.loads((STATE.parent / "lan-fixture.json").read_text())
der = base64.b64decode(fixture["certificateDer"])
context = ssl.create_default_context(cadata=ssl.DER_cert_to_PEM_cert(der))
context.check_hostname = False
url = None
deadline = time.monotonic() + 20
while not url and time.monotonic() < deadline:
    for candidate in fixture["urls"]:
        try:
            with urllib.request.urlopen(candidate + "/", context=context, timeout=3) as reply:
                assert reply.status == 200
            url = candidate
            break
        except (OSError, ValueError):
            continue
    if not url:
        time.sleep(.1)
assert url, "No phone HTTPS address reachable from this host"
with socket.socket() as reservation:
    reservation.bind(("127.0.0.1", 0))
    port = reservation.getsockname()[1]
environment = os.environ.copy()
for variable, name in (("TMPDIR", "tmp"), ("XDG_CACHE_HOME", "cache"), ("XDG_CONFIG_HOME", "config"), ("XDG_DATA_HOME", "data")):
    directory = STATE / name
    directory.mkdir(exist_ok=True)
    environment[variable] = str(directory)
profile = STATE / "profile"
profile.mkdir(exist_ok=True)
log = (STATE / "driver.log").open("w")
process = subprocess.Popen([str(ROOT / ".tools/geckodriver/geckodriver"), "--host", "127.0.0.1", "--port", str(port),
                            "--profile-root", str(STATE), "--log", "fatal"], env=environment, stdout=log, stderr=log)
base = f"http://127.0.0.1:{port}"
session = None

def request(method, path, body=None):
    data = None if body is None else json.dumps(body).encode()
    query = urllib.request.Request(base + path, data=data, method=method, headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(query, timeout=240) as reply:value = json.load(reply)["value"]
    except urllib.error.HTTPError as error:
        raise RuntimeError(json.load(error).get("value",{}).get("message","WebDriver failed")) from error
    if isinstance(value, dict) and "error" in value:
        raise RuntimeError(value["error"])
    return value

def execute(script, *args):
    return request("POST", f"/session/{session}/execute/sync", {"script": script, "args": list(args)})

def wait(script, seconds=30):
    deadline = time.monotonic() + seconds
    while not execute("return " + script):
        assert time.monotonic() < deadline, "Client browser condition timed out"
        time.sleep(.1)

try:
    deadline = time.monotonic() + 15
    while True:
        try:
            request("GET", "/status")
            break
        except OSError:
            assert time.monotonic() < deadline
            time.sleep(.1)
    created = request("POST", "/session", {"capabilities": {"alwaysMatch": {"browserName": "firefox", "acceptInsecureCerts": True,"webSocketUrl":True,
        "moz:firefoxOptions": {"args": ["-headless", "--no-remote", "--profile", str(profile)]}}}})
    session = created["sessionId"]
    request("POST",f"/session/{session}/timeouts",{"script":200000})
    request("POST", f"/session/{session}/window/rect", {"width": 1200, "height": 900})
    request("POST", f"/session/{session}/url", {"url": url})
    wait("!!document.querySelector('#composer')")
    assert execute("return Array.from(document.querySelectorAll('#main-nav [data-view]')).map(b=>b.dataset.view)") == ["chat", "models", "profile"]
    assert execute("return document.documentElement.lang") == "en"
    assert execute("return [...document.querySelectorAll('#main-nav button')].every(b=>b.querySelector('svg[aria-hidden=true][focusable=false] path'))")
    assert execute("return [...document.querySelectorAll('#main-nav button')].map(b=>b.lastChild.textContent)") == ["Chat","Models","Profile"]
    execute("document.querySelector('[data-view=profile]').click();document.querySelector('[data-preference-section=account]').click();document.querySelector('#profile-access').click()")
    assert execute("return [...document.querySelectorAll('[data-preference-section]')].map(b=>b.textContent)") == ["General","Personalization","Data controls","Account"]
    wait("document.querySelector('#login-dialog').open")
    execute("document.querySelector('#api-key').value=arguments[0];document.querySelector('#login-form').requestSubmit()", fixture["secret"])
    wait("!document.querySelector('#login-dialog').open")
    wait("document.querySelector('#profile-name')?.textContent === 'Client di prova'")
    statuses = execute("return Promise.all(arguments[0].map(path=>fetch(path,{headers:{Authorization:'Bearer '+arguments[1]}}).then(r=>r.status)))",
                       ["/api/status", "/api/admin/models", "/api/admin/queue", "/api/admin/clients"], fixture["secret"])
    assert statuses == [403, 403, 403, 403]
    execute("document.querySelector('[data-view=models]').click()")
    wait("document.querySelector('#catalog-state').textContent === 'Ready for requests'")
    assert execute("return document.querySelector('[data-native-only]').hidden");models_layout=check_models(request,execute,session,STATE);work_layout=check_work(request,execute,session,url,fixture,created["capabilities"]["webSocketUrl"],STATE)
    revision=check_revision(request,execute,session,created["capabilities"]["webSocketUrl"],STATE,fixture) if os.environ.get("NODELLM_REVISION16")=="1" else None
    execute("document.querySelector('[data-view=chat]').click()")
    wait("!document.querySelector('#chat-effort').disabled")
    execute("document.querySelector('#prompt').value='Rispondi solo: ciao.';document.querySelector('#composer').requestSubmit()")
    wait("document.querySelector('#stop-generation').hidden && !!document.querySelector('.message.assistant,.message.error')", 120)
    assert execute("return !document.querySelector('.message.error') && document.querySelector('.message.assistant').textContent.trim().length > 0")
    features=check_features(created['capabilities']['webSocketUrl'],ROOT,os.environ.get('NODELLM_CHAT_ACTIONS')=='1',os.environ.get('NODELLM_TIMELINE')=='1',os.environ.get('NODELLM_TOOL_CARDS')=='1')
    if os.environ.get('NODELLM_REMEMBER_ACCESS')=='1':features['rememberedAccess']=check_access(request,session,fixture,url,profile,lambda value:globals().__setitem__('session',value),created['capabilities']['webSocketUrl'])
    captures = []
    for width, height in ((1200, 900), (390, 844)):
        request("POST", f"/session/{session}/window/rect", {"width": width, "height": height})
        assert execute("return document.documentElement.scrollWidth <= innerWidth")
        path = STATE / f"client-{width}.png"
        path.write_bytes(base64.b64decode(request("GET", f"/session/{session}/screenshot")))
        captures.append(str(path.relative_to(ROOT)))
    report = {"passed": True, "url": url, "browser": created["capabilities"]["browserVersion"], "nativeMasterDenied": True,
              "threeClientPages": True, "revision16": revision, "modelsLayout": models_layout, "workLayout": work_layout, "englishInterface": True, "login": True, "realChat": True, "desktopAndMobile": True,
              "certificatePinnedBeforeBrowser": True, "certificateSha256": hashlib.sha256(der).hexdigest(), "captures": captures,**features}
    (STATE / "report.json").write_text(json.dumps(report, indent=2) + "\n")
    print(json.dumps({key: value for key, value in report.items() if key != "captures"}, indent=2))
except Exception:
    if session:
        diagnosis = execute("return {stopHidden:document.querySelector('#stop-generation')?.hidden,errors:Array.from(document.querySelectorAll('.message.error')).map(e=>e.textContent),messageCount:document.querySelectorAll('.message').length,model:document.querySelector('#chat-model')?.textContent,actions:window.__chatActionsReport}")
        diagnosis["jobs"] = execute("return fetch('/api/jobs',{headers:{Authorization:'Bearer '+arguments[0]}}).then(r=>r.json()).then(d=>d.jobs?.map(j=>({state:j.state,error:j.error,outputLength:j.output?.length})))",fixture["secret"])
        (STATE / "failure.json").write_text(json.dumps(diagnosis,indent=2))
        (STATE / "failure.png").write_bytes(base64.b64decode(request("GET",f"/session/{session}/screenshot")))
        print(json.dumps(diagnosis,indent=2),flush=True)
    raise
finally:
    if session:
        try:
            request("DELETE", f"/session/{session}")
        except OSError:
            pass
    process.terminate()
    try:
        process.wait(timeout=5)
    except subprocess.TimeoutExpired:
        process.kill()
        process.wait(timeout=5)
    log.close()
