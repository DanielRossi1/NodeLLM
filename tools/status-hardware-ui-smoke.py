"""Read-only native Status DOM/viewport/theme checks; restore exact theme, no model or preset writes."""
import base64
import json
import os
from pathlib import Path
import subprocess
import sys
import time

root=Path(__file__).resolve().parents[1];sys.path.insert(0,str(root/'tools/eval'))
from cdp import Page
os.environ['TMPDIR']=str(root/'build/tmp');folder=root/'build/status-hardware/ui';folder.mkdir(parents=True,exist_ok=True)
adb=[str(root/'.tools/android-sdk/platform-tools/adb')]
devices=[row.split()[0] for row in subprocess.check_output(adb+['devices'],text=True).splitlines()[1:] if len(row.split())>=2 and row.split()[1]=='device']
assert len(devices)==1;adb+=['-s',devices[0]]
page=Page(adb,'nodellm.android',9370);page.socket.settimeout(30);report={'passed':False}
def command(method,params):
    page.sequence+=1;sequence=page.sequence;page._send({'id':sequence,'method':method,'params':params})
    while True:
        response=page._receive()
        if response.get('id')==sequence:
            assert 'error' not in response,response
            return response.get('result',{})
def wait(expression):
    end=time.monotonic()+30
    while not page.evaluate(expression):assert time.monotonic()<end,'Status did not become ready';time.sleep(.1)
original=page.evaluate("({theme:document.documentElement.dataset.theme,stored:localStorage.getItem('nodellm-theme')})")
backup=folder/'theme-original-private.json'
if backup.exists():assert json.loads(backup.read_text())==original,'Preserve a changed user theme before retrying'
else:backup.touch(mode=0o600);backup.write_text(json.dumps(original));assert json.loads(backup.read_text())==original
try:
    page.evaluate("document.querySelector('[data-view=node]').click()")
    wait("document.querySelector('#live-status')?.textContent.startsWith('HTTPS')&&document.querySelector('#battery-temperature')?.textContent!=='—'")
    status=page.evaluate("import('/api.js').then(a=>a.request('/api/status'))")
    ids=[core['id'] for core in status['cpuCores']]
    assert ids and ids==sorted(set(ids))
    assert page.evaluate("[...document.querySelectorAll('#cpu-grid .core-tile')].map(t=>Number(t.children[0].textContent.replace('Core ','')))")==ids
    assert page.evaluate("document.querySelector('#battery-temperature').textContent")==f"{next(s for s in status['temperatures'] if s['id']=='battery')['celsius']:.1f} °C"
    assert page.evaluate("document.querySelectorAll('.battery-symbol').length===1 && document.querySelector('#resource-cpu').textContent.endsWith('%')")
    assert page.evaluate("document.querySelector('#ram-meter').getAttribute('aria-label')==='Available system RAM' && document.querySelector('#storage-meter').getAttribute('aria-label')==='Free storage volume'")
    other=[s for s in status['temperatures'] if s['id']!='battery' and not s['id'].lower().startswith('cpu')]
    assert page.evaluate("document.querySelector('#temperature-list').children.length")==len(other)
    page.evaluate("window.__statusCore=document.querySelector('#cpu-grid').firstChild;document.querySelector('.hardware-sensors').open=true")
    time.sleep(2.3)
    assert page.evaluate("window.__statusCore===document.querySelector('#cpu-grid').firstChild && document.querySelector('.hardware-sensors').open")
    captures=[]
    for width in [320,390,1024]:
        command('Emulation.setDeviceMetricsOverride',{'width':width,'height':900,'deviceScaleFactor':1,'mobile':width<650})
        for theme in ['light','dark']:
            page.evaluate(f"import('/theme.js').then(t=>t.setTheme('{theme}'))")
            page.evaluate("document.querySelector('#content').scrollTop=0")
            time.sleep(.15)
            assert page.evaluate("document.documentElement.scrollWidth<=innerWidth && document.querySelector('#content').scrollWidth<=document.querySelector('#content').clientWidth"),width
            assert page.evaluate("[...document.querySelectorAll('.core-tile,.battery-reading')].every(t=>{const b=t.getBoundingClientRect();return Math.abs(b.width-b.height)<2})"),'Hardware cells must be square'
            name=f'status-{width}-{theme}.png';shot=command('Page.captureScreenshot',{'format':'png','captureBeyondViewport':False})
            (folder/name).write_bytes(base64.b64decode(shot['data']));captures.append(name)
    command('Emulation.setDeviceMetricsOverride',{'width':320,'height':900,'deviceScaleFactor':1,'mobile':True})
    assert page.evaluate("""import('/status-hardware.js').then(h=>{
      h.render(document,{cpuCores:[{id:0,online:null,frequencyKHz:null}],temperatures:[],batteryPercent:-1});
      return document.querySelector('#battery-temperature').textContent==='Unavailable' &&
        document.querySelector('#content').scrollWidth<=document.querySelector('#content').clientWidth;
    })"""),'Unknown-reading fixture must fit the small viewport without inventing zeroes'
    page.evaluate("document.querySelector('[data-status-tab=queue]').click()")
    wait("!document.querySelector('#queue-panel').hidden && document.querySelector('#queue-status').textContent!=='Loading…'")
    assert page.evaluate("[...document.querySelectorAll('#queue-list>*')].every(n=>n.tagName==='DETAILS')")
    report.update(passed=True,coreIds=ids,availableClocks=sum(c['frequencyKHz'] is not None for c in status['cpuCores']),batteryTemperature=True,
                  squareCells=True,inPlacePolling=True,sensorsNotDuplicated=True,unknownFixtureFits=True,queueTab=True,widths=[320,390,1024],themes=['light','dark'],captures=captures)
finally:
    command('Emulation.clearDeviceMetricsOverride',{})
    page.evaluate(f"(async()=>{{const t=await import('/theme.js');t.setTheme({json.dumps(original.get('theme','system'))});const value={json.dumps(original['stored'])};if(value===null)localStorage.removeItem('nodellm-theme');else localStorage.setItem('nodellm-theme',value);delete window.__statusCore;document.querySelector('[data-view=chat]').click();}})()")
    assert page.evaluate("({theme:document.documentElement.dataset.theme,stored:localStorage.getItem('nodellm-theme')})")==original
    report['themeRestored']=True;page.close();partial=folder/'report.json.partial';partial.write_text(json.dumps(report,indent=2)+'\n');partial.replace(folder/'report.json')
print(json.dumps(report))
