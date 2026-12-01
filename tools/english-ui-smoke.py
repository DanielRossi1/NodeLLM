"""Read-only English UI regression on the app's visible WebView; preserve profile/model/presets."""
import argparse
import base64
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time
ROOT=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ROOT/'tools/eval'))
from cdp import Page
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--capture-original',action='store_true')
parser.add_argument('--preflight',action='store_true',help='Verify preserved state and idle queue before installing')
parser.add_argument('--report-dir',type=Path,default=Path('build/english/native'))
args=parser.parse_args();folder=(ROOT/args.report_dir).resolve();assert folder.is_relative_to(ROOT)
folder.mkdir(parents=True,exist_ok=True);os.environ['TMPDIR']=str(ROOT/'build/tmp')
adb=[str(ROOT/'.tools/android-sdk/platform-tools/adb')]
devices=[line.split()[0]for line in subprocess.check_output(adb+['devices'],text=True).splitlines()[1:]if len(line.split())>=2 and line.split()[1]=='device']
assert len(devices)==1,'Connect one authorized phone';adb+=['-s',devices[0]]
window=subprocess.check_output(adb+['shell','dumpsys','window'],text=True)
assert not re.search(r'(?:mShowingLockscreen|isStatusBarKeyguard|mDreamingLockscreen)=true',window),'Unlock phone before visible UI regression'
subprocess.run(adb+['shell','am','start','-f','0x20000000','-n','nodellm.android/.MainActivity'],check=True,capture_output=True)
time.sleep(2);page=Page(adb,'nodellm.android',9356);page.socket.settimeout(30)
backup=folder/'original-private.json';report={'passed':False}
def wait(expression):
    end=time.monotonic()+120
    while not page.evaluate(expression):
        assert time.monotonic()<end,'UI not ready';time.sleep(.2)
def state():
    return page.evaluate("(async()=>{const a=await import('/api.js'),l=await a.request('/api/admin/models');return {profile:await a.request('/api/profile'),active:l.active,presets:Object.fromEntries(await Promise.all(l.models.map(async m=>[m.id,await a.request(`/api/admin/models/${m.id}/preset`)])))};})()")
def normalized(value):
    # Older APIs omitted the implicit F16 default; preserve the original backup bytes.
    factory="Sei un assistente utile. Rispondi nella lingua dell'utente."
    current=(ROOT/'core/src/main/kotlin/nodellm/core/NodeInstructions.kt').read_text().split('const val DEFAULT="',1)[1].split('"',1)[0]
    profile={**{key:'' for key in ['occupation','expertise','interests','responseStyle']},**value['profile']}
    presets={key:{'kvCache':'F16',**preset,'systemPrompt':current if preset.get('systemPrompt')==factory else preset.get('systemPrompt')} for key,preset in value['presets'].items()}
    return {**value,'profile':profile,'presets':presets}
def capture(name):
    page.sequence+=1;sequence=page.sequence
    page._send({'id':sequence,'method':'Page.captureScreenshot','params':{'format':'png','captureBeyondViewport':False}})
    while True:
        result=page._receive()
        if result.get('id')==sequence:break
    (folder/f'{name}.png').write_bytes(base64.b64decode(result['result']['data']))
try:
    wait("document.body.dataset.native==='true' && !!document.querySelector('#main-nav [data-view=chat]')")
    wait("(async()=>{const a=await import('/api.js');return (await a.request('/api/admin/models')).active!==null;})()")
    original=state()
    if args.capture_original:
        assert not backup.exists(),'Existing backup must not be overwritten';backup.touch(mode=0o600)
        backup.write_text(json.dumps(original,ensure_ascii=False));assert json.loads(backup.read_text())==original
        print(json.dumps({'backupVerified':True}));sys.exit(0)
    assert normalized(json.loads(backup.read_text()))==normalized(original),'Profile/model/presets differ from the pre-install backup'
    if args.preflight:
        assert page.evaluate("(async()=>{const a=await import('/api.js');return !(await a.request('/api/admin/queue')).jobs.some(j=>['RUNNING','QUEUED'].includes(j.state));})()"),'User requests are active'
        assert page.evaluate("import('/api.js').then(a=>a.request('/api/admin/node')).then(n=>!n.engineBusy)"),'Inference runtime is still occupied, including after cancellation or expiry'
        assert page.evaluate("import('/api.js').then(a=>a.request('/api/admin/tool-approvals')).then(r=>r.approvals.length===0)"),'User tool approvals are pending'
        assert page.evaluate("import('/api.js').then(a=>a.request('/api/admin/node')).then(n=>n.activity?.busy===false)"),'A conversation, question, tool or model operation is active, or its observation is unavailable'
        assert page.evaluate("import('/api.js').then(a=>a.request('/api/admin/models')).then(m=>['IDLE','PAUSED','FAILED','COMPLETED'].includes(m.download?.state))"),'A model download is active or its state is unavailable'
        print(json.dumps({'preflightPassed':True,'engineIdle':True,'noPendingApprovals':True}));sys.exit(0)
    assert page.evaluate('document.documentElement.lang')=='en'
    labels=page.evaluate("[...document.querySelectorAll('#main-nav button')].map(b=>b.lastChild.textContent)")
    assert labels==['Chat','Status','Models','Administration','Profile'];report['fiveEnglishPages']=True
    for view,title in [('chat','Chat'),('node','Status'),('models','Models'),('admin','Administration'),('profile','Profile')]:
        page.evaluate(f"document.querySelector('[data-view={view}]').click()")
        wait(f"document.querySelector('#page-title').textContent==={json.dumps(title)}")
        if view=='node':wait("document.querySelector('#live-status').textContent.startsWith('HTTPS')")
        if view=='models':wait("document.querySelector('#catalog-state').textContent==='Ready for requests'")
        if view=='profile':wait("document.querySelector('#profile-role').textContent==='Master on this phone'")
        if view=='admin':wait("document.querySelector('#admin-status').textContent.includes('registered')")
        assert page.evaluate('document.documentElement.scrollWidth<=innerWidth'),f'{view} overflows' 
        capture(view)
    assert page.evaluate("[...document.querySelectorAll('[data-preference-section]')].map(b=>b.textContent)")==['General','Personalization','Data controls','Account']
    page.evaluate("document.querySelector('[data-view=admin]').click();document.querySelector('[data-admin-tab=server]').click()")
    assert page.evaluate("[...document.querySelectorAll('[data-node-section]')].map(b=>b.textContent)")==['LAN access','Priority','Tools','Model downloads','Skills']
    page.evaluate("document.querySelector('[data-view=chat]').click();document.querySelector('#composer-plus').click()")
    wait("!document.querySelector('#chat-effort').disabled")
    assert page.evaluate("[...document.querySelectorAll('[data-tool] span')].map(b=>b.textContent)")==['Web search','Deep research','Code execution','Images','MCP']
    assert page.evaluate("document.querySelector('#prompt').placeholder")=='Message NodeLLM…';capture('tools')
    page.evaluate("document.querySelector('#composer-plus').click();document.querySelector('#history-toggle').click()")
    assert page.evaluate("document.querySelector('#new-chat').textContent")=='New chat'
    page.evaluate("document.querySelector('#history-close').click()")
    quota=page.evaluate("(async()=>{const a=await import('/api.js'),l=(await a.request('/api/attachments')).limits;try{await a.request('/api/attachments',{method:'POST',body:JSON.stringify({name:'quota-language.txt',bytes:l.fileBytes+1})});return null;}catch(e){return {status:e.status,code:e.code,message:e.message};}})()")
    assert quota['status']==413 and quota['code']=='ATTACHMENT_QUOTA' and quota['message'].startswith('The file exceeds')
    report['nativeAttachment413']=True
    assert state()==original
    report.update(passed=True,profileUnchanged=True,modelAndPresetsUnchanged=True,englishHistoryAndTools=True,noGenerationOrProfileWrites=True)
finally:
    page.close()
    if not args.capture_original and not args.preflight:(folder/'report.json').write_text(json.dumps(report,indent=2)+'\n')
if not report['passed']:raise SystemExit('English UI checks failed')
print(json.dumps(report))
