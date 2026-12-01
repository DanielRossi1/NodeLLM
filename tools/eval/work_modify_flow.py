"""Real model: in a NEW project conversation, fix an existing file. Expects project.read_file then project.write_file
(approved here as the phone master), a new version with the bug fixed, and a file card. Own fixture only."""
import json, subprocess, sys, time, uuid
from pathlib import Path
root = Path(__file__).resolve().parents[2]; sys.path.insert(0, str(root / 'tools/eval'))
from cdp import Page
folder = root / (sys.argv[1] if len(sys.argv) > 1 else 'build/eval-audit/modify'); folder.mkdir(parents=True, exist_ok=True)
adb = [str(root / '.tools/android-sdk/platform-tools/adb')]
page = Page(adb, 'nodellm.android', 9364); page.socket.settimeout(120); ev = page.evaluate
api = lambda path, method='GET', body=None: ev("import('/api.js').then(a=>a.request(%s,%s))" % (json.dumps(path), json.dumps({'method': method, **({'body': json.dumps(body)} if body is not None else {})})))
def wait(code, seconds=60, what=None):
    end = time.time() + seconds
    while not ev(code):
        assert time.time() < end, what or code; time.sleep(1)
shot = lambda name: (folder / f'{name}.png').write_bytes(subprocess.check_output(adb + ['exec-out', 'screencap', '-p']))
assert ev("document.querySelector('#stop-generation')?.hidden!==false"), 'a response is running: the phone is in use'
BUGGY = 'def media(valori):\n    totale = 0\n    for v in valori:\n        totale += v\n    return totale / (len(valori) - 1)\n\nprint(media([2, 4, 6]))\n'
title = 'Modify fixture ' + str(uuid.uuid4())[:8]; report = {'passed': False}
project = api('/api/projects', 'POST', {'title': title})['id']
try:
    api(f'/api/projects/{project}/files/write', 'POST', {'path': 'calc.py', 'content': BUGGY, 'expectedVersion': 0})
    ev("document.querySelector('#main-nav [data-view=chat]').click();document.querySelector('[data-chat-mode=work]').click()")
    wait("document.body.dataset.workView==='landing'&&!!document.querySelector('[data-project-id=\"%s\"]')" % project)
    ev("document.querySelector('[data-project-id=\"%s\"]').click()" % project); wait("document.body.dataset.workView==='project'")
    ev("const t=document.querySelector('#prompt');t.value='In calc.py la media di [2, 4, 6] viene sbagliata. Correggi il bug nel file.';t.dispatchEvent(new Event('input',{bubbles:true}));document.querySelector('#composer').requestSubmit()")
    started = time.time(); seen = []
    while time.time() - started < 1200:
        tools = ev("[...document.querySelectorAll('.tool-card summary span:first-child')].map(s=>s.textContent)")
        seen = tools or seen
        if ev("!!document.querySelector('[data-tool-approval=\"true\"]')"):
            report.setdefault('approvalAfterMinutes', round((time.time() - started) / 60, 2)); shot('1-approval')
            ev("document.querySelector('[data-tool-approval=\"true\"]').click()")
        assert ev("document.body.dataset.view==='chat'"), 'the app left the chat page during the run (phone in use?)'
        if ev("document.querySelector('#stop-generation')?.hidden&&!!document.querySelector('.message.assistant,.message.error,.file-card')"): break
        time.sleep(3)
    report['minutes'] = round((time.time() - started) / 60, 2); report['toolCards'] = seen; shot('2-done')
    report['answer'] = ev("([...document.querySelectorAll('.message.assistant .answer,.message.error')].pop()||{textContent:''}).textContent.slice(-400)")
    saved = api(f'/api/projects/{project}/files/read', 'POST', {'path': 'calc.py'})
    report['version'] = saved['version']; report['content'] = saved['content']
    report['fileCard'] = ev("!!document.querySelector('.message .file-card')")
    report['fixed'] = saved['version'] == 2 and '- 1)' not in saved['content'] and 'len(valori)' in saved['content']
    report['passed'] = report['fixed'] and report['fileCard']
finally:
    for chat in api('/api/chats')['chats']:
        if chat.get('projectId') == project: api('/api/chats/' + chat['id'], 'DELETE')
    api('/api/projects/' + project, 'DELETE'); ev("document.querySelector('[data-chat-mode=chat]')?.click()")
    report['cleaned'] = all(p['id'] != project for p in api('/api/projects')['projects'])
    (folder / 'report.json').write_text(json.dumps(report, indent=1, ensure_ascii=False)); print(json.dumps(report, indent=1, ensure_ascii=False)); page.close()
