"""Read-only master checks for RAM verdicts and activity; never switches models or edits profiles."""
import base64
import json
import os
from pathlib import Path
import subprocess
import sys
import time
ROOT=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ROOT/'tools/eval'))
from cdp import Page
folder=ROOT/'build/client-activity/native'
os.environ['TMPDIR']=str(ROOT/'build/tmp')
a=[str(ROOT/'.tools/android-sdk/platform-tools/adb')]
devices=[x.split()[0] for x in subprocess.check_output(a+['devices'],text=True).splitlines()[1:] if len(x.split())>=2 and x.split()[1]=='device']
assert len(devices)==1;a+=['-s',devices[0]]
p=Page(a,'nodellm.android',9357);p.socket.settimeout(150)
def wait(test):
    end=time.monotonic()+150
    while not p.evaluate(test):
        assert time.monotonic()<end,'Native activity check timed out';time.sleep(.1)
def capture(name):
    p.sequence+=1;seq=p.sequence;p._send({'id':seq,'method':'Page.captureScreenshot','params':{'format':'png'}})
    while True:
        result=p._receive()
        if result.get('id')==seq:break
    (folder/f'{name}.png').write_bytes(base64.b64decode(result['result']['data']))
try:
    original=json.loads((folder/'original-private.json').read_text())
    def state():
        return p.evaluate("(async()=>{const a=await import('/api.js'),l=await a.request('/api/admin/models');return {profile:await a.request('/api/profile'),active:l.active,presets:Object.fromEntries(await Promise.all(l.models.map(async m=>[m.id,await a.request(`/api/admin/models/${m.id}/preset`)])))};})()")
    wait("document.body.dataset.native==='true' && !!document.querySelector('#main-nav [data-view=models]')")
    assert state()==original
    result=p.evaluate("(async()=>{const a=await import('/api.js'),repo='bartowski/SmolLM2-135M-Instruct-GGUF',l=await a.request('/api/admin/models/variants',{method:'POST',body:JSON.stringify({repository:repo})}),f=l.files.find(x=>x.path.endsWith('Q4_K_M.gguf'));if(!f)throw Error('Fixture variant missing');const r=await a.request('/api/admin/models/estimate',{method:'POST',body:JSON.stringify({repository:repo,revision:l.revision,path:f.path,contextSize:512})});return r;})()")
    m=result['memory'];required=m['estimatedBaseBytes']+m['runtimeReserveBytes']
    assert required==m['estimatedRequiredBytes'] and m['ramAvailableBytes']>0 and m['runtimeReserveBytes']==512*2**20
    assert m['fit']==('INSUFFICIENT' if required>m['ramAvailableBytes'] else 'LIKELY_FITS')
    p.evaluate("document.querySelector('[data-view=models]').click()")
    wait("document.querySelector('#catalog-state').textContent==='Ready for requests'")
    wait("!!document.querySelector('[data-memory-id] strong')")
    capture('memory-library')
    p.evaluate("(async()=>{const a=await import('/api.js'),v=await import('/model-variants.js'),repo='bartowski/SmolLM2-135M-Instruct-GGUF',l=await a.request('/api/admin/models/variants',{method:'POST',body:JSON.stringify({repository:repo})}),f=l.files.find(x=>x.path.endsWith('Q4_K_M.gguf')),library=await a.request('/api/admin/models'),root=document.querySelector('#model-variants');root.replaceChildren();v.append(root,f,repo,l.revision,library,a.sessionClient(),()=>true,()=>{throw Error('Download must not start')});root.querySelector('details').open=true;})()")
    wait("!!document.querySelector('#model-variants strong') && !document.querySelector('#model-variants button').disabled")
    p.evaluate("document.querySelector('#model-variants').scrollIntoView({block:'center'})");capture('memory-huggingface')
    caps=p.evaluate("(async()=>{const a=await import('/api.js');return await a.request('/api/capabilities');})()")
    assert caps['imageInput']==False
    p.evaluate("document.querySelector('[data-view=profile]').click();document.querySelector('[data-preference-section=general]').click();document.querySelector('#profile-activity').click()")
    wait("document.querySelector('#activity-dialog').open && !document.querySelector('#activity-body').hidden")
    assert p.evaluate("document.querySelectorAll('.activity-cell').length")==365
    capture('activity-master')
    p.evaluate("document.querySelector('#activity-close').click()")
    assert state()==original
    report=dict(passed=True,remoteGgufEstimate=m,automaticVariantVerdict=True,localVerdicts=True,masterActivityView=True,photosAvailable=False,profileModelPresetsPreserved=True,noGenerationOrDownloadOrProfileWrites=True)
    (folder/'activity-report.json').write_text(json.dumps(report,indent=2)+'\n');print(json.dumps({'passed':True,'fit':m['fit']}))
finally:p.close()
