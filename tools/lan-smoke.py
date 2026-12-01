"""Run a real browser against an installed NodeLLM test APK, revoke its temporary key on exit."""
import argparse
import hashlib
import uuid
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import time
from eval.idle import require_idle
from instrument_guard import refuse_if_interactive

ROOT = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--serial", help="Optional authorized ADB device")
parser.add_argument("--report-dir",type=Path,default=Path("build/continuation"))
parser.add_argument("--allow-interrupt",action="store_true",help="Allow am instrument to force-stop NodeLLM while it is in front")
parser.add_argument("--chat-actions",action="store_true")
parser.add_argument("--timeline",action="store_true")
parser.add_argument("--tool-cards",action="store_true")
parser.add_argument("--prompts",action="store_true")
parser.add_argument("--history-search",action="store_true")
parser.add_argument("--history-title",action="store_true")
parser.add_argument("--message-hold",action="store_true")
parser.add_argument("--math",action="store_true")
parser.add_argument("--revision",action="store_true")
parser.add_argument("--remember-access",action="store_true")
args = parser.parse_args()
STATE=ROOT/args.report_dir;STATE.mkdir(parents=True,exist_ok=True)
os.environ["TMPDIR"]=str(ROOT/"build/tmp")
os.environ["NODELLM_LAN_STATE"]=str(STATE)
if args.chat_actions:os.environ["NODELLM_CHAT_ACTIONS"]="1"
if args.tool_cards:os.environ["NODELLM_TOOL_CARDS"]="1"
if args.timeline:os.environ["NODELLM_TIMELINE"]="1"
if args.prompts:os.environ["NODELLM_PROMPTS"]="1"
if args.history_search:os.environ["NODELLM_HISTORY_SEARCH"]="1"
if args.history_title:os.environ["NODELLM_HISTORY_TITLE"]="1"
if args.message_hold:os.environ["NODELLM_MESSAGE_HOLD"]="1"
if args.math:os.environ["NODELLM_MATH"]="1"
if args.revision:os.environ["NODELLM_REVISION16"]="1"
if args.remember_access:os.environ["NODELLM_REMEMBER_ACCESS"]="1"
adb = str(ROOT / ".tools/android-sdk/platform-tools/adb")
devices = [line.split()[0] for line in subprocess.check_output([adb, "devices"], text=True).splitlines()[1:]
           if len(line.split()) >= 2 and line.split()[1] == "device"]
serial = args.serial or (devices[0] if len(devices) == 1 else None)
assert serial in devices, "Connect one authorized target or specify --serial"
command = [adb, "-s", serial]
fixture = STATE / "lan-fixture.json"


def instrumentation(action):
    require_idle(command)
    print(refuse_if_interactive(command, args.allow_interrupt))
    history = ["-e", "lanHistory", "true"] if args.history_title and action == "create" else []  # isolated client with its own history
    result = subprocess.run(command + ["shell", "am", "instrument", "-w", "-e", "lan", action] + history +
                                     ["nodellm.android.test/nodellm.android.SmokeInstrumentation"],
                            capture_output=True, text=True, timeout=90, check=True)
    (STATE / f"lan-{action}.log").write_text(result.stdout + result.stderr)
    report = json.loads(subprocess.check_output(command + ["exec-out", "run-as", "nodellm.android", "cat",
                                                          "files/smoke/report.json"], timeout=30))
    assert report["passed"], report.get("error", "LAN fixture operation failed")


def reopen():
    subprocess.run(command + ["shell", "am", "start", "-n", "nodellm.android/.MainActivity"],
                   check=True, timeout=30, stdout=subprocess.DEVNULL)


try:
    instrumentation("create")
    fixture.write_bytes(subprocess.check_output(command + ["exec-out", "run-as", "nodellm.android", "cat",
                                                           "files/smoke/lan-fixture.json"], timeout=30))
    fixture.chmod(0o600)
    reopen()
    if args.revision:
        sys.path.insert(0,str(ROOT/'tools/eval'))
        from cdp import Page
        temporary=json.loads(fixture.read_text());assert temporary['userId'].startswith('lan-smoke-')
        uuid.UUID(temporary['userId'].removeprefix('lan-smoke-'))
        for _ in range(120):
            pid=subprocess.check_output(command+['shell','pidof','nodellm.android'],text=True).strip()
            sockets=subprocess.check_output(command+['shell','cat','/proc/net/unix'],text=True)
            if '@webview_devtools_remote_'+pid in sockets:break
            time.sleep(.25)
        page=Page(command,'nodellm.android',9393)
        try:
            deadline=time.monotonic()+60
            while not page.evaluate("document.body?.dataset.native==='true' && !!document.querySelector('#main-nav')"):
                assert time.monotonic()<deadline,'Native UI not ready';time.sleep(.2)
            changed=page.evaluate("import('/api.js').then(async a=>{const key=(await a.request('/api/admin/clients')).clients.find(c=>c.id==="+json.dumps(temporary['id'])+"&&c.userId==="+json.dumps(temporary['userId'])+");if(!key)throw Error('Fixture key missing');return a.request('/api/admin/clients/'+key.id,{method:'PATCH',body:JSON.stringify({priority:'LOW',maximumTokens:512,dailyTokenLimit:50000,expiresAt:key.settings.expiresAt})});})")
            assert changed['saved'];(STATE/'revision-fixture-budget.json').write_text(json.dumps({'onlyTemporaryUser':temporary['userId'],'maximumTokens':512,'priority':'LOW'}))
        finally:page.close()
    subprocess.run([sys.executable, str(ROOT / "tools/lan-browser-checks.py")], check=True, cwd=ROOT, timeout=300)
finally:
    try:
        instrumentation("cleanup")
        # Prompt fixtures are already deleted via owner API; remove their empty test-user file too.
        if fixture.exists():
            user=json.loads(fixture.read_text())["userId"]
            assert user.startswith("lan-smoke-");uuid.UUID(user.removeprefix("lan-smoke-"))
            digest=hashlib.sha256(user.encode()).hexdigest()
            subprocess.run(command+["shell","run-as","nodellm.android","rm","-f",f"files/prompts/{digest}.json",f"files/prompts/{digest}.json.partial"],check=True,timeout=30)
    finally:
        fixture.unlink(missing_ok=True)
        profile = STATE / "browser/profile"
        if profile.exists():
            shutil.rmtree(profile)
        reopen()
