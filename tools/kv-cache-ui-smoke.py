"""Verify cache controls in the actual native WebView without changing saved settings."""
import base64
import json
import os
from pathlib import Path
import subprocess
import sys
ROOT=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ROOT/'tools/eval'))
from cdp import Page
os.environ['TMPDIR']=str(ROOT/'build/tmp')
folder=ROOT/'build/kv-cache/ui';folder.mkdir(parents=True,exist_ok=True)
adb=[str(ROOT/'.tools/android-sdk/platform-tools/adb')]
devices=[line.split()[0] for line in subprocess.check_output(adb+['devices'],text=True).splitlines()[1:]
         if len(line.split())>=2 and line.split()[1]=='device']
assert len(devices)==1
page=Page(adb+['-s',devices[0]],'nodellm.android',9362);page.socket.settimeout(120)
report={'passed':False}
try:
    assert page.evaluate("document.body.dataset.native==='true'")
    page.evaluate((ROOT/'tools/eval/kv-cache-ui.js').read_text())
    report=page.evaluate('window.__kvCacheSmoke()');assert report['passed']
    page.sequence+=1;sequence=page.sequence
    page._send({'id':sequence,'method':'Page.captureScreenshot','params':{'format':'png','captureBeyondViewport':False}})
    while True:
        response=page._receive()
        if response.get('id')==sequence:break
    (folder/'cache-preview.png').write_bytes(base64.b64decode(response['result']['data']))
    page.evaluate("document.querySelector('[data-view=chat]').click()")
finally:
    (folder/'report.json').write_text(json.dumps(report,indent=2)+'\n');page.close()
print(json.dumps({'passed':report['passed'],'levels':report.get('levels'),'noPresetOrModelWrites':report.get('noPresetOrModelWrites')}))
