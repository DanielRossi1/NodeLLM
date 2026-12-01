"""Native coding workspace with isolated project/file/chat fixtures and verified cleanup."""
import argparse
import base64
import json
import os
from pathlib import Path
import subprocess
import sys
import time
import uuid

root=Path(__file__).resolve().parents[1];sys.path.insert(0,str(root/'tools/eval'))
from cdp import Page
parser=argparse.ArgumentParser(description=__doc__);parser.add_argument('--report-dir',type=Path,default=Path('build/work-projects/ui'));args=parser.parse_args()
os.environ['TMPDIR']=str(root/'build/tmp');folder=(root/args.report_dir).resolve();assert folder.is_relative_to(root);folder.mkdir(parents=True,exist_ok=True)
adb=[str(root/'.tools/android-sdk/platform-tools/adb')]
devices=[r.split()[0] for r in subprocess.check_output(adb+['devices'],text=True).splitlines()[1:] if len(r.split())>=2 and r.split()[1]=='device']
assert len(devices)==1;adb+=['-s',devices[0]]
page=Page(adb,'nodellm.android',9375);page.socket.settimeout(60);title='Pocket weather '+str(uuid.uuid4())[:8];report={'passed':False}
def evaluate(js):return page.evaluate(js)
def command(method,params):
 page.sequence+=1;sequence=page.sequence;page._send({'id':sequence,'method':method,'params':params})
 while True:
  response=page._receive()
  if response.get('id')==sequence:
   assert 'error' not in response,response
   return response.get('result',{})
def capture(name):
 shot=command('Page.captureScreenshot',{'format':'png','captureBeyondViewport':False});(folder/name).write_bytes(base64.b64decode(shot['data']))
original=evaluate("({theme:document.documentElement.dataset.theme,stored:localStorage.getItem('nodellm-theme')})")
chats=evaluate("import('/api.js').then(a=>a.request('/api/chats')).then(r=>r.chats)")
projects=evaluate("import('/api.js').then(a=>a.request('/api/projects')).then(r=>r.projects)")
backup=folder/f'original-{title}-private.json';backup.touch(mode=0o600);backup.write_text(json.dumps({'theme':original,'chats':chats,'projects':projects,'fixtureTitle':title}));assert json.loads(backup.read_text())['chats']==chats
try:
 evaluate((root/'tools/eval/work-ui-smoke.js').read_text())
 report['editorRun']=evaluate(f'window.__workPrepare({json.dumps(title)})')
 report['conversation']=evaluate('window.__workChat()')
 for width in [320,390,1024]:
  command('Emulation.setDeviceMetricsOverride',{'width':width,'height':900,'deviceScaleFactor':1,'mobile':width<650})
  for theme in ['light','dark']:
   evaluate(f"import('/theme.js').then(t=>t.setTheme('{theme}'))");time.sleep(.15)
   report['files']=evaluate('window.__workFiles()');evaluate("document.querySelector('#work-panel').scrollTop=0");capture(f'work-{width}-{theme}.png')
   report['viewer']=evaluate('window.__workViewer()');capture(f'viewer-{width}-{theme}.png')
   assert evaluate('window.__workCloseViewer()'),'Escape closes the viewer'
   report['layout']=evaluate('window.__workLayout()');capture(f'conversations-{width}-{theme}.png')
 report.update(passed=True,widths=[320,390,1024],themes=['light','dark'],fixtureOnly=True)
finally:
 evaluate("import('/work-ui.js').then(w=>w.clear())")
 cleanup=evaluate(f"""(async()=>{{const a=await import('/api.js');const projects=(await a.request('/api/projects')).projects.filter(p=>p.title==={json.dumps(title)});for(const p of projects){{for(const c of (await a.request('/api/chats')).chats.filter(c=>c.projectId===p.id))await a.request(`/api/chats/${{c.id}}/family`,{{method:'DELETE'}});await a.request(`/api/projects/${{p.id}}`,{{method:'DELETE'}});}}return {{chats:(await a.request('/api/chats')).chats,projects:(await a.request('/api/projects')).projects}};}})()""")
 assert sorted(cleanup['chats'],key=lambda c:c['id'])==sorted(chats,key=lambda c:c['id']),'Unrelated chats changed'
 assert sorted(cleanup['projects'],key=lambda c:c['id'])==sorted(projects,key=lambda c:c['id']),'Unrelated projects changed'
 command('Emulation.clearDeviceMetricsOverride',{})
 evaluate(f"(async()=>{{const t=await import('/theme.js');t.setTheme({json.dumps(original.get('theme','system'))});const value={json.dumps(original['stored'])};if(value===null)localStorage.removeItem('nodellm-theme');else localStorage.setItem('nodellm-theme',value);document.querySelector('#main-nav [data-view=chat]').click();delete window.__workTest;delete window.__workPrepare;delete window.__workChat;delete window.__workLayout;}})()")
 assert evaluate("({theme:document.documentElement.dataset.theme,stored:localStorage.getItem('nodellm-theme')})")==original
 report.update(fixtureRemoved=True,unrelatedChatsProjectsPreserved=True,themeRestored=True);page.close()
 partial=folder/'report.json.partial';partial.write_text(json.dumps(report,indent=2)+'\n');partial.replace(folder/'report.json')
print(json.dumps(report))
