"""Exercise Chat/Work with real Android touches and keyboard input; own fixture project, verified cleanup.

Requires an unlocked phone with NodeLLM visible. Coordinates come from the live DOM and a
calibration tap, never from fixed device values. The fixture project and its chats are deleted.
"""
import argparse
import json
from pathlib import Path
import re
import shlex
import subprocess
import sys
import time
import uuid

root = Path(__file__).resolve().parents[1]; sys.path.insert(0, str(root / 'tools/eval'))
from cdp import Page
parser = argparse.ArgumentParser(description=__doc__); parser.add_argument('--report-dir', type=Path, default=Path('build/work-touch'))
args = parser.parse_args(); folder = (root / args.report_dir).resolve(); folder.mkdir(parents=True, exist_ok=True)
adb = [str(root / '.tools/android-sdk/platform-tools/adb')]
devices = [r.split()[0] for r in subprocess.check_output(adb + ['devices'], text=True).splitlines()[1:] if r.endswith('device')]
assert len(devices) == 1, 'exactly one authorized device required'; adb += ['-s', devices[0]]
assert 'isKeyguardShowing=false' in subprocess.check_output(adb + ['shell', 'dumpsys', 'window'], text=True), 'unlock the phone first'
page = Page(adb, 'nodellm.android', 9361); page.socket.settimeout(60); ev = page.evaluate
title = 'Touch fixture ' + str(uuid.uuid4())[:8]; report = {'passed': False, 'steps': []}; step_no = 0
api = lambda path, method='GET', body=None: ev("import('/api.js').then(a=>a.request(%s,%s))" % (json.dumps(path), json.dumps({'method': method, **({'body': json.dumps(body)} if body is not None else {})})))

def shell(*command): subprocess.run(adb + ['shell', *command], check=True)
def shot(name):
    global step_no; step_no += 1
    (folder / f'{step_no:02d}-{name}.png').write_bytes(subprocess.check_output(adb + ['exec-out', 'screencap', '-p']))
def wait(code, seconds=30, what=None):
    end = time.time() + seconds
    while not ev(code):
        if time.time() > end: raise AssertionError(what or code)
        time.sleep(0.3)
def calibrate():
    ev("window.__touch=null;addEventListener('pointerdown',e=>{window.__touch=[e.clientX,e.clientY]},{capture:true,once:true})")
    width, height = map(int, re.findall(r'(\d+)x(\d+)', subprocess.check_output(adb + ['shell', 'wm', 'size'], text=True))[-1])
    x, y = width // 2, height // 2; shell('input', 'tap', str(x), str(y)); wait('!!window.__touch', 5, 'calibration tap not received')
    cx, cy = ev('window.__touch'); ratio = ev('devicePixelRatio')
    return ratio, x - cx * ratio, y - cy * ratio
def tap(selector=None, text=None, within='body'):
    find = ("[...document.querySelectorAll(%s)].find(e=>e.textContent.trim()===%s&&e.getClientRects().length)" % (json.dumps(within + ' button,' + within + ' summary'), json.dumps(text))
            if text else 'document.querySelector(%s)' % json.dumps(selector))
    box = ev("(()=>{const e=%s;if(!e)return null;e.scrollIntoView({block:'nearest'});const r=e.getBoundingClientRect();return r.width&&r.height?[r.left+r.width/2,r.top+r.height/2]:null})()" % find)
    assert box, f'not visible: {selector or text}'
    shell('input', 'tap', str(round(box[0] * ratio + dx)), str(round(box[1] * ratio + dy))); time.sleep(0.6)
def type_text(value): shell('input', 'text', shlex.quote(value.replace(' ', '%s'))); time.sleep(0.5)
def check(name, condition, detail=None):
    report['steps'].append({'step': name, 'passed': bool(condition), **({'detail': detail} if detail is not None else {})})
    assert condition, f'{name}: {detail}'
def confirm_dialog():
    for _ in range(20):
        subprocess.run(adb + ['shell', 'uiautomator', 'dump', '/sdcard/nodellm-touch.xml'], capture_output=True)
        xml = subprocess.run(adb + ['shell', 'cat', '/sdcard/nodellm-touch.xml'], capture_output=True, text=True).stdout
        match = re.search(r'text="(OK|Ok|Yes)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
        if match:
            x1, y1, x2, y2 = map(int, match.groups()[1:]); shell('input', 'tap', str((x1 + x2) // 2), str((y1 + y2) // 2)); return True
        time.sleep(0.5)
    return False

before = {'chats': {c['id'] for c in api('/api/chats')['chats']}, 'projects': {p['id'] for p in api('/api/projects')['projects']}, 'profile': api('/api/profile')}
assert ev("document.querySelector('#stop-generation')?.hidden!==false&&!document.querySelector('dialog[open]')"), 'the app is in use (response running or dialog open): retry later'
try:
    ev("document.querySelector('#main-nav [data-view=chat]').click()"); wait("document.body.dataset.view==='chat'")
    ratio, dx, dy = calibrate(); report['calibration'] = {'ratio': ratio, 'dx': dx, 'dy': dy}
    if ev("document.body.dataset.workMode") == 'work': tap('[data-chat-mode=chat]'); wait("document.body.dataset.workMode==='chat'")
    shot('chat'); check('header switch visible', ev("document.querySelectorAll('.app-header [data-chat-mode]').length===2&&document.querySelector('#page-title').hidden"))
    tap('[data-chat-mode=work]'); wait("document.body.dataset.workView==='landing'&&!!document.querySelector('.work-landing h2')"); shot('work-landing')
    check('Work tap opens project home', ev("document.querySelector('[data-chat-mode=work]').getAttribute('aria-pressed')==='true'"))
    tap('#history-toggle'); wait("!document.querySelector('#history-drawer').inert"); time.sleep(0.4); shot('drawer-projects')
    check('drawer lists projects', ev("document.querySelector('#history-heading').textContent==='Your projects'&&document.querySelector('#new-chat').textContent==='New project'"))
    tap('#new-chat'); wait("document.querySelector('#project-dialog').open"); tap('#project-title'); type_text(title); shot('new-project-dialog')
    tap(text='Save project', within='#project-dialog'); wait("document.body.dataset.workView==='project'&&!!document.querySelector('.work-conversations')", 15)
    report['project'] = next(p['id'] for p in api('/api/projects')['projects'] if p['title'] == title); shot('project-home')
    check('project page has bar, list and composer', ev("document.querySelector('.work-project-title').textContent===%s&&document.querySelector('#composer').getBoundingClientRect().height>0" % json.dumps(title)))
    tap('#prompt'); time.sleep(1); type_text('Reply with the single word OK.'); shot('project-typing')
    check('composer visible above keyboard', ev("document.querySelector('#composer').getBoundingClientRect().bottom<=innerHeight"))
    tap('#composer .send'); wait("document.body.dataset.workView==='conversation'", 10, 'send did not open the conversation')
    wait("document.querySelector('#stop-generation').hidden&&!!document.querySelector('.message.assistant,.message.error')", 300, 'no answer'); shell('input', 'keyevent', 'KEYCODE_BACK') if ev("document.body.classList.contains('keyboard-open')") else None
    time.sleep(1); shot('project-conversation'); answer = ev("(document.querySelector('.message.assistant .answer')||document.querySelector('.message.assistant,.message.error')).textContent.trim()")
    check('real answer in project conversation', 'OK' in answer.upper() and not ev("!!document.querySelector('.message.error')"), answer[:120])
    time.sleep(1.5); report['chats'] = [c['id'] for c in api('/api/chats')['chats'] if c.get('projectId') == report['project']]
    check('chat saved in project', len(report['chats']) == 1)
    tap('.work-project-title'); wait("document.body.dataset.workView==='project'&&document.querySelectorAll('.work-conversations>button').length===1"); shot('project-list')
    tap('.work-conversations>button'); wait("document.body.dataset.workView==='conversation'&&!!document.querySelector('.message.assistant')", 15); check('reopen conversation by tap', True)
    tap('#work-files'); wait("!!document.querySelector('#work-path')"); tap('#work-path'); type_text('src/main.js'); tap(text='New file', within='#work-new-file')
    wait("!document.querySelector('#work-code').disabled"); tap('#work-code'); type_text('print(6*7)'); shell('input', 'keyevent', 'KEYCODE_BACK'); time.sleep(0.8)
    tap('#work-save'); wait("document.querySelector('#work-file-status').textContent==='Saved'", 15); shot('file-saved')
    tap('#work-run'); wait("/WAITING_APPROVAL|COMPLETED/.test(document.querySelector('#work-output').textContent)||/Denied/.test(document.querySelector('#work-file-status').textContent)", 30)
    time.sleep(0.8); onscreen = "(e=>{const r=e.getBoundingClientRect();return r.height>0&&r.top>=0&&r.bottom<=innerHeight})(document.querySelector(%s))"
    if ev("!!document.querySelector('#work-allow')&&!document.querySelector('#work-allow').hidden"):
        shot('run-approval'); check('approval request visible after Run', ev(onscreen % "'#work-allow'")); tap('#work-allow')
    wait("document.querySelector('#work-output').textContent.startsWith('COMPLETED')", 30); time.sleep(0.8); shot('run-output')
    check('run result visible', ev(onscreen % "'#work-output'"))
    check('Run by tap prints 42', '42' in ev("document.querySelector('#work-output').textContent"))
    tap('#work-files'); wait("document.body.dataset.workView==='conversation'"); check('Files toggles back to the conversation', True)
    tap('.work-back'); wait("document.body.dataset.workView==='landing'&&!!document.querySelector('[data-project-id=\"%s\"]')" % report['project']); shot('back-to-projects')
    tap('[data-project-id="%s"]' % report['project']); wait("document.body.dataset.workView==='project'"); tap('.work-project-menu>summary'); time.sleep(0.4); shot('project-menu')
    tap(text='Delete project', within='.work-project-options'); check('native confirm accepted', confirm_dialog())
    wait("document.body.dataset.workView==='landing'", 15); check('project deleted by UI', all(p['id'] != report['project'] for p in api('/api/projects')['projects']))
    other = api('/api/projects', 'POST', {'title': title + ' elsewhere'})['id']; report['elsewhere'] = other
    tap('#history-toggle'); wait("!!document.querySelector('#history-list [data-project-id=\"%s\"]')" % other, 15); tap('#history-list [data-project-id="%s"]' % other)
    wait("document.body.dataset.workView==='project'"); api('/api/projects/' + other, 'DELETE'); tap('#work-files')
    wait("document.body.dataset.workView==='landing'&&!document.querySelector('#toast').hidden", 15, 'deleted project left a dead page'); shot('deleted-elsewhere')
    check('project deleted elsewhere returns to the list', 'no longer available' in ev("document.querySelector('#toast').textContent"))
    tap('[data-chat-mode=chat]'); wait("document.body.dataset.workMode==='chat'"); time.sleep(0.5); tap('#history-toggle'); wait("!document.querySelector('#history-drawer').inert&&document.querySelector('#history-status').textContent!=='Loading…'", 15)
    shot('chat-drawer'); check('Chat drawer shows chats again', ev("document.querySelector('#history-heading').textContent==='Your chats'"))
    tap('#history-close'); report['passed'] = True
finally:
    # Only this run's own records: the phone owner may be using the app at the same time.
    for chat in api('/api/chats')['chats']:
        if chat['id'] in report.get('chats', []) or chat.get('projectId') in {report.get('project'), report.get('elsewhere')} - {None}: api('/api/chats/' + chat['id'], 'DELETE')
    for fixture in [report.get('project'), report.get('elsewhere')]:
        if fixture and any(p['id'] == fixture for p in api('/api/projects')['projects']): api('/api/projects/' + fixture, 'DELETE')
    remaining = {c['id'] for c in api('/api/chats')['chats']}; projects = {p['id'] for p in api('/api/projects')['projects']}
    report['restored'] = (before['chats'] <= remaining and not remaining & set(report.get('chats', [])) and before['projects'] <= projects
                          and not projects & {report.get('project'), report.get('elsewhere')} and api('/api/profile') == before['profile'])
    (folder / 'report.json').write_text(json.dumps(report, indent=1)); print(json.dumps(report, indent=1)); page.close()
