"""Real Work flow on the phone: the model writes a project file after approval, then the user opens and edits it.
Own fixture project only; it and its chats are deleted at the end. The phone must not be in use."""
import json, subprocess, sys, time, uuid
from pathlib import Path
root = Path(__file__).resolve().parents[2]; sys.path.insert(0, str(root / 'tools/eval'))
from cdp import Page
folder = root / 'build/eval-files/work'; folder.mkdir(parents=True, exist_ok=True)
adb = [str(root / '.tools/android-sdk/platform-tools/adb')]
page = Page(adb, 'nodellm.android', 9362); page.socket.settimeout(120); ev = page.evaluate
api = lambda path, method='GET', body=None: ev("import('/api.js').then(a=>a.request(%s,%s))" % (json.dumps(path), json.dumps({'method': method, **({'body': json.dumps(body)} if body is not None else {})})))
def wait(code, seconds=60, what=None):
    end = time.time() + seconds
    while not ev(code):
        assert time.time() < end, what or code; time.sleep(0.5)
def shot(name): (folder / f'{name}.png').write_bytes(subprocess.check_output(adb + ['exec-out', 'screencap', '-p']))
assert ev("document.querySelector('#stop-generation')?.hidden!==false"), 'a response is running: the phone is in use'
title = 'File fixture ' + str(uuid.uuid4())[:8]; report = {'passed': False}
project = api('/api/projects', 'POST', {'title': title})['id']
try:
    ev("document.querySelector('#main-nav [data-view=chat]').click();document.querySelector('[data-chat-mode=work]').click()")
    wait("document.body.dataset.workView==='landing'&&!!document.querySelector('[data-project-id=\"%s\"]')" % project)
    ev("document.querySelector('[data-project-id=\"%s\"]').click()" % project); wait("document.body.dataset.workView==='project'")
    ev("const t=document.querySelector('#prompt');t.value='Scrivimi un programma Python che prende una foto in bianco e nero e la converte in RGB, senza usare AI.';t.dispatchEvent(new Event('input',{bubbles:true}));document.querySelector('#composer').requestSubmit()")
    started = time.time()
    wait("!!document.querySelector('[data-tool-approval=\"true\"]')||(document.querySelector('#stop-generation').hidden&&!!document.querySelector('.message.assistant,.message.error'))", 900, 'no write proposal')
    report['proposalMinutes'] = round((time.time() - started) / 60, 2)
    report['proposed'] = ev("!!document.querySelector('[data-tool-approval=\"true\"]')")
    if not report['proposed']:
        report['answer'] = ev("(document.querySelector('.message.assistant')||document.querySelector('.message.error')).textContent.slice(-600)"); shot('no-proposal'); raise AssertionError('model answered without writing')
    ev("document.querySelector('[data-tool-approval=\"true\"]').scrollIntoView({block:'center'})"); time.sleep(1); shot('1-approval')
    report['approvalNote'] = ev("document.querySelector('.tool-approval span').textContent")
    ev("document.querySelector('[data-tool-approval=\"true\"]').click()")
    wait("document.querySelector('#stop-generation').hidden&&!document.querySelector('[data-tool-approval]')", 900, 'run did not finish')
    report['totalMinutes'] = round((time.time() - started) / 60, 2); time.sleep(1); shot('2-conversation')
    files = api(f'/api/projects/{project}')['files']; report['files'] = [(f['path'], f.get('createdBy'), f['bytes']) for f in files]
    assert any(f.get('createdBy') == 'model' for f in files), 'no AI file written'
    path = next(f['path'] for f in files if f.get('createdBy') == 'model')
    wait("!!document.querySelector('.message .file-card')", 30, 'no file card in the conversation'); time.sleep(0.5); shot('3-file-card')
    ev("document.querySelector('.message .file-card').click()"); wait("!!document.querySelector('#file-viewer .file-viewer-body')", 20, 'card did not open the viewer'); time.sleep(0.5)
    report['opened'] = ev("document.querySelector('#file-viewer .file-viewer-body').textContent.slice(0,300)"); shot('4-viewer')
    ev("document.querySelector('#work-edit').click()"); wait("!!document.querySelector('#work-code')", 10)
    ev("const c=document.querySelector('#work-code');c.value+='\\n\\nNota aggiunta a mano.';c.dispatchEvent(new Event('input',{bubbles:true}));document.querySelector('#work-save').click()")
    wait("document.querySelector('#work-file-status').textContent==='Saved'", 20); shot('5-edited')
    ev("document.querySelector('#file-viewer [aria-label=\"Close file\"]').click();document.querySelector('#work-files').click()")
    wait("!!document.querySelector('.work-file-list [data-created-by=\"model\"]')", 20, 'AI mark missing in Files'); time.sleep(0.5); shot('6-files')
    saved = api(f'/api/projects/{project}/files/read', 'POST', {'path': path})
    report['edited'] = saved['content'].endswith('Nota aggiunta a mano.') and saved['version'] == 2
    report['markKept'] = next(f for f in api(f'/api/projects/{project}')['files'] if f['path'] == path).get('createdBy') == 'model'
    assert report['edited'] and report['markKept']; report['passed'] = True
finally:
    for chat in api('/api/chats')['chats']:
        if chat.get('projectId') == project: api('/api/chats/' + chat['id'], 'DELETE')
    api('/api/projects/' + project, 'DELETE'); ev("document.querySelector('[data-chat-mode=chat]')?.click()")
    report['cleaned'] = all(p['id'] != project for p in api('/api/projects')['projects'])
    (folder / 'report.json').write_text(json.dumps(report, indent=1, ensure_ascii=False)); print(json.dumps(report, indent=1, ensure_ascii=False)); page.close()
