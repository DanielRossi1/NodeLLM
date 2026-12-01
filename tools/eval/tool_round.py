"""One real-model round over the Unsloth-style tools through the phone UI (master channel, own fixtures only).

Usage: python3 tools/eval/tool_round.py [report-dir] [case ...]. Each case creates its own fixtures, sends one prompt
through the composer, approves ASK tools as the phone master, records tool cards, answer and timings, checks the
result and deletes only what it created. The phone must be idle (no response running, no dialog open).
"""
import json, subprocess, sys, time, uuid
from pathlib import Path
root = Path(__file__).resolve().parents[2]; sys.path.insert(0, str(root / 'tools/eval'))
from cdp import Page
import tool_round_cases as cases

folder = root / (sys.argv[1] if len(sys.argv) > 1 else 'build/eval-tools/round'); folder.mkdir(parents=True, exist_ok=True)
chosen = sys.argv[2:] or list(cases.CASES)
adb = [str(root / '.tools/android-sdk/platform-tools/adb')]
page = Page(adb, 'nodellm.android', 9365); page.socket.settimeout(180); ev = page.evaluate

def api(path, method='GET', body=None):
    return ev("import('/api.js').then(a=>a.request(%s,%s))" % (json.dumps(path), json.dumps({'method': method, **({'body': json.dumps(body)} if body is not None else {})})))
def wait(code, seconds=60, what=None):
    end = time.time() + seconds
    while not ev(code):
        assert time.time() < end, what or code; time.sleep(1)
def shot(name): (folder / f'{name}.png').write_bytes(subprocess.check_output(adb + ['exec-out', 'screencap', '-p']))
def idle(): return ev("document.querySelector('#stop-generation')?.hidden!==false&&!document.querySelector('dialog[open]')")

def open_chat(title=None, project=None):
    """Fresh chat (or the fixture chat titled [title]) in Chat mode, or a new conversation of a Work [project]."""
    ev("document.querySelector('#main-nav [data-view=chat]').click()"); wait("document.body.dataset.view==='chat'")
    if project:
        ev("document.querySelector('[data-chat-mode=work]').click()")
        wait("document.body.dataset.workView==='landing'&&!!document.querySelector('[data-project-id=\"%s\"]')" % project)
        ev("document.querySelector('[data-project-id=\"%s\"]').click()" % project); wait("document.body.dataset.workView==='project'"); return
    if ev("document.body.dataset.workMode") == 'work': ev("document.querySelector('[data-chat-mode=chat]').click()"); wait("document.body.dataset.workMode==='chat'")
    ev("document.querySelector('#history-toggle').click()"); wait("!document.querySelector('#history-drawer').inert")
    if title:
        wait("[...document.querySelectorAll('.history-entry')].some(b=>b.textContent===%s)" % json.dumps(title), 20, 'fixture chat not listed')
        ev("[...document.querySelectorAll('.history-entry')].find(b=>b.textContent===%s).click()" % json.dumps(title))
        wait("document.querySelectorAll('.message').length>0", 20)
    else: ev("document.querySelector('#new-chat').click()"); wait("document.querySelector('#history-drawer').inert")

def select(tools):
    """Sets exactly [tools] among the composer toggles (the + menu)."""
    ev("document.querySelector('#composer-plus').click()"); time.sleep(1)
    for button in ev("[...document.querySelectorAll('#composer-menu [data-tool]')].map(b=>[b.dataset.tool,b.getAttribute('aria-pressed')==='true',b.disabled])"):
        if (button[0] in tools) != button[1]:
            assert not button[2], f'{button[0]} is disabled'; ev("document.querySelector('#composer-menu [data-tool=\"%s\"]').click()" % button[0])
    ev("document.querySelector('#composer-plus').click()")

def send(prompt, minutes):
    ev("(()=>{const t=document.querySelector('#prompt');t.value=%s;t.dispatchEvent(new Event('input',{bubbles:true}));document.querySelector('#composer').requestSubmit()})()" % json.dumps(prompt))
    started, cards, approvals = time.time(), [], 0; time.sleep(3)
    while time.time() - started < minutes * 60:
        cards = ev("[...document.querySelectorAll('.tool-card summary span:first-child')].map(s=>s.textContent)") or cards
        if ev("!!document.querySelector('[data-tool-approval=\"true\"]')"):
            approvals += 1; ev("document.querySelector('[data-tool-approval=\"true\"]').click()"); time.sleep(2); continue
        assert ev("document.body.dataset.view==='chat'"), 'the app left the chat page (phone in use?)'
        if ev("document.querySelector('#stop-generation')?.hidden&&!!document.querySelector('.message.assistant:last-of-type,.message.error')"): break
        time.sleep(3)
    else: ev("document.querySelector('#stop-generation')?.click()"); raise AssertionError(f'no answer within {minutes} minutes')
    answer = ev("(()=>{const m=[...document.querySelectorAll('.message.assistant,.message.error')].pop();return m?m.textContent.slice(-1500):''})()")
    return {'minutes': round((time.time() - started) / 60, 2), 'toolCards': cards, 'approvals': approvals, 'answer': answer}

def own_chats(before):
    return [c for c in api('/api/chats')['chats'] if c['id'] not in before]

results = {}
assert idle(), 'the phone is in use (response running or dialog open): retry later'
for name in chosen:
    case = cases.CASES[name]; tag = str(uuid.uuid4())[:8]; before = {c['id'] for c in api('/api/chats')['chats']}
    context, result = {'tag': tag}, {'passed': False}
    try:
        context.update(case['setup'](api, ev, tag) if 'setup' in case else {})
        open_chat(context.get('chatTitle'), context.get('project')); select(case.get('tools', []))
        result.update(send(case['prompt'], case.get('minutes', 15))); shot(f'{name}-done')
        result.update(case['check'](api, ev, context, result)); result['passed'] = bool(result.get('ok'))
    except Exception as error:
        result['error'] = f'{type(error).__name__}: {error}'
        try: shot(f'{name}-failed')
        except Exception: pass
    finally:
        try:
            for chat in own_chats(before): api('/api/chats/' + chat['id'], 'DELETE')
            if 'cleanup' in case: case['cleanup'](api, ev, context)
            result['cleaned'] = True
        except Exception as error: result['cleaned'] = f'{type(error).__name__}: {error}'
    results[name] = result; print(name, json.dumps(result, ensure_ascii=False)[:600], flush=True)
    (folder / 'report.json').write_text(json.dumps(results, indent=1, ensure_ascii=False))
ev("document.querySelector('[data-chat-mode=chat]')?.click()"); page.close()
print('passed', sum(r['passed'] for r in results.values()), 'of', len(results))
