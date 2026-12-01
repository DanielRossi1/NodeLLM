"""Verify compact Models on Android without loading, saving or deleting real models."""
import base64
import json
import os
from pathlib import Path
import subprocess
import sys
import time

root=Path(__file__).resolve().parents[1];sys.path.insert(0,str(root/'tools/eval'))
from cdp import Page
os.environ['TMPDIR']=str(root/'build/tmp');folder=root/'build/models-layout/ui';folder.mkdir(parents=True,exist_ok=True)
adb=[str(root/'.tools/android-sdk/platform-tools/adb')]
devices=[r.split()[0] for r in subprocess.check_output(adb+['devices'],text=True).splitlines()[1:] if len(r.split())>=2 and r.split()[1]=='device']
assert len(devices)==1;adb+=['-s',devices[0]]
page=Page(adb,'nodellm.android',9373);page.socket.settimeout(30);report={'passed':False}
def command(method,params):
    page.sequence+=1;sequence=page.sequence;page._send({'id':sequence,'method':method,'params':params})
    while True:
        response=page._receive()
        if response.get('id')==sequence:
            assert 'error' not in response,response
            return response.get('result',{})
def wait(expression):
    end=time.monotonic()+30
    while not page.evaluate(expression):assert time.monotonic()<end,expression;time.sleep(.1)
def capture(name):
    shot=command('Page.captureScreenshot',{'format':'png','captureBeyondViewport':False});(folder/name).write_bytes(base64.b64decode(shot['data']))
original=page.evaluate("({theme:document.documentElement.dataset.theme,stored:localStorage.getItem('nodellm-theme')})")
backup=folder/'theme-original-private.json'
if backup.exists():assert json.loads(backup.read_text())==original,'Changed theme needs a fresh backup'
else:backup.touch(mode=0o600);backup.write_text(json.dumps(original));assert json.loads(backup.read_text())==original
try:
    state=page.evaluate("import('/api.js').then(a=>a.request('/api/admin/models'))");model=state['active'];assert model
    saved=page.evaluate(f"import('/api.js').then(a=>a.request('/api/admin/models/{model}/preset'))")
    page.evaluate("document.querySelector('#main-nav [data-view=models]').click()")
    wait("!!document.querySelector('[data-library-model]')&&document.querySelector('#catalog-state').textContent==='Ready for requests'")
    assert page.evaluate(f"document.querySelector('[data-library-model]').dataset.libraryModel==={json.dumps(model)}")
    assert page.evaluate("document.querySelector('#model-hub').tagName==='SECTION' && [...document.querySelectorAll('.model-library-details')].every(d=>!d.open)")
    assert page.evaluate("document.querySelector('#model-import').getBoundingClientRect().top<document.querySelector('#catalog-model').getBoundingClientRect().top")
    assert page.evaluate("[...document.querySelectorAll('.model-load')].every(b=>b.offsetHeight>=44&&!b.closest('summary')&&!b.closest('details'))")
    for width in [320,390,1024]:
        command('Emulation.setDeviceMetricsOverride',{'width':width,'height':900,'deviceScaleFactor':1,'mobile':width<650})
        for theme in ['light','dark']:
            page.evaluate(f"import('/theme.js').then(t=>t.setTheme('{theme}'));document.querySelector('#content').scrollTop=0")
            time.sleep(.15)
            assert page.evaluate("document.documentElement.scrollWidth<=innerWidth&&document.querySelector('#content').scrollWidth<=document.querySelector('#content').clientWidth"),width
            assert page.evaluate("document.querySelector('#model-import').getBoundingClientRect().bottom<innerHeight-document.querySelector('#main-nav').offsetHeight")
            capture(f'models-{width}-{theme}.png')
    command('Emulation.setDeviceMetricsOverride',{'width':390,'height':900,'deviceScaleFactor':1,'mobile':True})
    page.evaluate("document.querySelector('#model-find').click()")
    assert page.evaluate("document.activeElement.id==='model-query'")
    page.evaluate("[...document.querySelectorAll('#model-capabilities button')].find(b=>b.textContent==='Model settings').click()")
    wait("!!document.querySelector('.model-preset form')")
    assert page.evaluate("document.querySelector('.model-library-details').open && document.querySelector('.model-preset').open && document.activeElement.matches('.model-preset>summary')")
    assert page.evaluate("[...document.querySelector('.model-preset select').options].map(o=>o.value).join(',')==='F16,Q8_0,Q4_0,Q5_1,Q5_0,Q4_1,IQ4_NL,BF16,F32'")
    wait("document.querySelector('.model-preset .model-memory').textContent.includes('KV cache')")
    page.evaluate("window.__modelsPreset=document.querySelector('.model-preset form')")
    time.sleep(2.3)
    assert page.evaluate("window.__modelsPreset===document.querySelector('.model-preset form')&&document.querySelector('.model-library-details').open")
    command('Emulation.setDeviceMetricsOverride',{'width':320,'height':900,'deviceScaleFactor':1,'mobile':True})
    assert page.evaluate("document.querySelector('#content').scrollWidth<=document.querySelector('#content').clientWidth")
    capture('preset-320.png')
    assert page.evaluate(f"import('/api.js').then(a=>a.request('/api/admin/models/{model}/preset'))")==saved
    # Detached model list exercises quick actions with callbacks that record only; no real mutation.
    fixture=page.evaluate("""(async()=>{
      const m=await import('/model-library.js'),root=document.createElement('div');root.id='models-layout-fixture';document.querySelector('#content').append(root);
      const calls=[],model={id:'layout-fixture',displayName:'<img src=x onerror=fail>'+('long-name-'.repeat(8)),bytes:1024,sha256:'f'.repeat(64),descriptor:{quantization:'Q4_K_M',declaredInputs:['text']}};
      m.render(root,{models:[model],active:null},{working:false,active:()=>false,client:()=>{throw Error('Unexpected preset request')},send:(...a)=>calls.push(a),action:(label,callback)=>{const b=document.createElement('button');b.textContent=label;b.onclick=callback;return b;}});
      const d=root.querySelector('.model-library-details');d.querySelector('summary').click();d.querySelector('summary').click();if(calls.length)throw Error('Expansion mutated model');
      root.querySelector('.model-load').click();root.scrollIntoView({block:'center'});
      return {calls,closed:!d.open,literal:!root.querySelector('img'),fits:document.querySelector('#content').scrollWidth<=document.querySelector('#content').clientWidth};
    })()""")
    assert fixture=={'calls':[['/api/admin/models/layout-fixture/load']],'closed':True,'literal':True,'fits':True},fixture
    capture('fixture-320.png');page.evaluate("document.querySelector('#models-layout-fixture').remove();delete window.__modelsPreset")
    report.update(passed=True,activeFirst=True,quickActions=True,collapsedInitially=True,searchShortcutFocus=True,presetShortcut=True,
                  pollingPreservesEditor=True,cacheLevelsPreserved=True,noRealModelOrPresetWrites=True,fixtureActionsIsolated=True,
                  widths=[320,390,1024],themes=['light','dark'])
finally:
    command('Emulation.clearDeviceMetricsOverride',{})
    page.evaluate(f"(async()=>{{document.querySelector('#models-layout-fixture')?.remove();delete window.__modelsPreset;const t=await import('/theme.js');t.setTheme({json.dumps(original.get('theme','system'))});const value={json.dumps(original['stored'])};if(value===null)localStorage.removeItem('nodellm-theme');else localStorage.setItem('nodellm-theme',value);document.querySelector('#main-nav [data-view=models]').click();}})()")
    assert page.evaluate("({theme:document.documentElement.dataset.theme,stored:localStorage.getItem('nodellm-theme')})")==original
    report['themeRestored']=True;page.close();partial=folder/'report.json.partial';partial.write_text(json.dumps(report,indent=2)+'\n');partial.replace(folder/'report.json')
print(json.dumps(report))
