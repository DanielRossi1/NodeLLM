"""Check navigation SVGs, labels, targets and themes in the real Android WebView."""
import base64
import json
import os
from pathlib import Path
import subprocess
import sys
import time

root=Path(__file__).resolve().parents[1];sys.path.insert(0,str(root/'tools/eval'))
from cdp import Page
os.environ['TMPDIR']=str(root/'build/tmp');folder=root/'build/navigation-icons/ui';folder.mkdir(parents=True,exist_ok=True)
adb=[str(root/'.tools/android-sdk/platform-tools/adb')]
devices=[r.split()[0] for r in subprocess.check_output(adb+['devices'],text=True).splitlines()[1:] if len(r.split())>=2 and r.split()[1]=='device']
assert len(devices)==1;adb+=['-s',devices[0]]
page=Page(adb,'nodellm.android',9372);page.socket.settimeout(30);report={'passed':False}
def command(method,params):
    page.sequence+=1;sequence=page.sequence;page._send({'id':sequence,'method':method,'params':params})
    while True:
        response=page._receive()
        if response.get('id')==sequence:
            assert 'error' not in response,response
            return response.get('result',{})
original=page.evaluate("({theme:document.documentElement.dataset.theme,stored:localStorage.getItem('nodellm-theme')})")
backup=folder/'theme-original-private.json'
if backup.exists():assert json.loads(backup.read_text())==original,'Changed theme needs a fresh backup'
else:backup.touch(mode=0o600);backup.write_text(json.dumps(original));assert json.loads(backup.read_text())==original
try:
    expected=['chat','node','models','admin','profile']
    assert page.evaluate("[...document.querySelectorAll('#main-nav button')].map(b=>b.dataset.view)")==expected
    assert page.evaluate("[...document.querySelectorAll('#main-nav button')].map(b=>b.lastChild.textContent)")==['Chat','Status','Models','Administration','Profile']
    for destination in expected:
        page.evaluate(f"document.querySelector('#main-nav [data-view={destination}]').click()")
        assert page.evaluate(f"document.body.dataset.view==='{destination}' && document.querySelectorAll('#main-nav [aria-current=page]').length===1 && document.querySelector('#main-nav [aria-current=page]').dataset.view==='{destination}'")
    assert page.evaluate("[...document.querySelectorAll('#main-nav button')].every(b=>{const s=b.querySelector('svg');return s?.namespaceURI==='http://www.w3.org/2000/svg' && s.getAttribute('aria-hidden')==='true' && s.getAttribute('focusable')==='false' && s.getAttribute('stroke')==='currentColor' && s.querySelector('path')})")
    assert page.evaluate("new Set([...document.querySelectorAll('#main-nav svg')].map(s=>s.innerHTML)).size===5")
    assert page.evaluate("import('/navigation-icons.js').then(m=>{try{m.navigationIcon('constructor');return false}catch{return true}})")
    captures=[]
    for width in [320,390,1024]:
        command('Emulation.setDeviceMetricsOverride',{'width':width,'height':900,'deviceScaleFactor':1,'mobile':width<650})
        for theme in ['light','dark']:
            page.evaluate(f"import('/theme.js').then(t=>t.setTheme('{theme}'))")
            page.evaluate("document.querySelector('#main-nav [data-view=node]').click()")
            time.sleep(.2)
            assert page.evaluate("document.documentElement.scrollWidth<=innerWidth && [...document.querySelectorAll('#main-nav button')].every(b=>{const r=b.getBoundingClientRect(),s=b.querySelector('svg').getBoundingClientRect();return r.width>=44&&r.height>=44&&r.left>=0&&r.right<=innerWidth&&s.width===24&&s.height===28})"),width
            assert page.evaluate("getComputedStyle(document.querySelector('#main-nav [aria-current=page] svg')).color!==getComputedStyle(document.querySelector('#main-nav [data-view=chat] svg')).color")
            name=f'navigation-{width}-{theme}.png';shot=command('Page.captureScreenshot',{'format':'png','captureBeyondViewport':False})
            (folder/name).write_bytes(base64.b64decode(shot['data']));captures.append(name)
    report.update(passed=True,fiveMasterPages=True,distinctSvgIcons=True,visibleEnglishLabels=True,decorativeIcons=True,
                  activeDestination=True,min44pxTargets=True,widths=[320,390,1024],themes=['light','dark'],captures=captures)
finally:
    command('Emulation.clearDeviceMetricsOverride',{})
    page.evaluate(f"(async()=>{{const t=await import('/theme.js');t.setTheme({json.dumps(original.get('theme','system'))});const value={json.dumps(original['stored'])};if(value===null)localStorage.removeItem('nodellm-theme');else localStorage.setItem('nodellm-theme',value);document.querySelector('#main-nav [data-view=node]').click();}})()")
    assert page.evaluate("({theme:document.documentElement.dataset.theme,stored:localStorage.getItem('nodellm-theme')})")==original
    report['themeRestored']=True;page.close();partial=folder/'report.json.partial';partial.write_text(json.dumps(report,indent=2)+'\n');partial.replace(folder/'report.json')
print(json.dumps(report))
