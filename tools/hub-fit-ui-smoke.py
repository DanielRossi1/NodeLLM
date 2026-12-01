"""Dedicated HF section, one real metadata estimate, plus labelled synthetic RAM-state fixtures."""
import base64
import json
import os
from pathlib import Path
import subprocess
import sys
import time

root=Path(__file__).resolve().parents[1];sys.path.insert(0,str(root/'tools/eval'))
from cdp import Page
os.environ['TMPDIR']=str(root/'build/tmp');folder=root/'build/work-projects/hub';folder.mkdir(parents=True,exist_ok=True)
adb=[str(root/'.tools/android-sdk/platform-tools/adb')]
devices=[r.split()[0] for r in subprocess.check_output(adb+['devices'],text=True).splitlines()[1:] if len(r.split())>=2 and r.split()[1]=='device']
assert len(devices)==1;page=Page(adb+['-s',devices[0]],'nodellm.android',9376);page.socket.settimeout(90);report={'passed':False}
def command(method,params):
 page.sequence+=1;sequence=page.sequence;page._send({'id':sequence,'method':method,'params':params})
 while True:
  response=page._receive()
  if response.get('id')==sequence:
   assert 'error' not in response,response
   return response.get('result',{})
def wait(expression,seconds=60):
 end=time.monotonic()+seconds
 while not page.evaluate(expression):assert time.monotonic()<end,expression;time.sleep(.1)
original=page.evaluate("({theme:document.documentElement.dataset.theme,stored:localStorage.getItem('nodellm-theme')})")
p=folder/'theme-original-private.json';p.touch(mode=0o600,exist_ok=False);p.write_text(json.dumps(original));assert json.loads(p.read_text())==original
try:
 page.evaluate("document.querySelector('#main-nav [data-view=models]').click()")
 wait("!!document.querySelector('[data-library-model]')")
 assert page.evaluate("document.querySelector('#model-hub').tagName==='SECTION'&&!document.querySelector('#model-hub>summary')&&document.querySelector('#model-search').offsetHeight>0")
 page.evaluate("document.querySelector('#model-find').click()")
 assert page.evaluate("document.activeElement.id==='model-query'")
 info=page.evaluate("""(async()=>{
 const a=await import('/api.js'),v=await import('/model-variants.js'),library=await a.request('/api/admin/models');
 let repository=library.models.filter(m=>m.repository).sort((x,y)=>x.bytes-y.bytes)[0]?.repository;
 if(!repository){const s=await a.request('/api/admin/models/search',{method:'POST',body:JSON.stringify({query:'SmolLM2-135M-Instruct-GGUF'})});repository=s.repositories[0]?.id;}
 if(!repository)throw Error('No real metadata repository available');
 const variants=await a.request('/api/admin/models/variants',{method:'POST',body:JSON.stringify({repository})});
 const file=variants.files.find(f=>f.supported&&f.bytes<=library.maximumModelBytes);if(!file)throw Error('No supported variant');
 const root=document.createElement('div');root.id='hub-fit-fixture';document.querySelector('#model-variants').append(root);window.__hubFit={downloads:0,active:true};
 v.append(root,file,repository,variants.revision,library,async(path,options)=>{const result=await a.request(path,options);window.__hubFit.memory=result.memory;return result;},()=>window.__hubFit.active,()=>{window.__hubFit.downloads++;});
 return {repository,path:file.path};})()""")
 wait("!!window.__hubFit.memory && document.querySelector('#hub-fit-fixture .hub-variant').dataset.fit!=='PENDING'")
 result=page.evaluate("import('/model-memory.js').then(m=>({verdict:m.assessment(window.__hubFit.memory).state,rendered:document.querySelector('#hub-fit-fixture .hub-variant').dataset.fit,memory:window.__hubFit.memory,downloads:window.__hubFit.downloads}))")
 assert result['verdict']==result['rendered'] and result['downloads']==0
 report['remote']={**info,**result}
 states=page.evaluate("""(async()=>{
 const {append}=await import('/model-variants.js'),root=document.querySelector('#hub-fit-fixture');
 for(const [name,required,available] of [['Fits example',150,1000],['Insufficient example',1500,1000]])append(root,{path:name+'.gguf',bytes:100,supported:true},'fixture/repo','f'.repeat(40),{maximumModelBytes:10000,defaultContextSize:2048},async()=>({memory:{weightsBytes:100,kvBytes:25,estimatedBaseBytes:125,runtimeReserveBytes:25,estimatedRequiredBytes:required,ramAvailableBytes:available}}),()=>true,()=>{throw Error('No fixture downloads');});
 await new Promise(r=>setTimeout(r,30));const cards=[...root.querySelectorAll('.hub-variant')].slice(-2);return cards.map(c=>({state:c.dataset.fit,shadow:getComputedStyle(c).boxShadow}));})()""")
 assert states[0]['state']=='LIKELY_FITS' and states[0]['shadow']=='none' and states[1]['state']=='INSUFFICIENT' and states[1]['shadow']!='none',states
 command('Emulation.setDeviceMetricsOverride',{'width':390,'height':900,'deviceScaleFactor':1,'mobile':True})
 page.evaluate("import('/theme.js').then(t=>t.setTheme('dark'));document.querySelector('#model-hub').scrollIntoView({block:'start'})")
 time.sleep(.2);assert page.evaluate("document.querySelector('#content').scrollWidth<=document.querySelector('#content').clientWidth")
 shot=command('Page.captureScreenshot',{'format':'png','captureBeyondViewport':False});(folder/'huggingface-390-dark.png').write_bytes(base64.b64decode(shot['data']))
 report.update(passed=True,dedicatedSection=True,automaticRealMetadata=True,noDownloadOrSelection=True,syntheticStates=states)
finally:
 page.evaluate("if(window.__hubFit)window.__hubFit.active=false;document.querySelector('#hub-fit-fixture')?.remove();delete window.__hubFit")
 command('Emulation.clearDeviceMetricsOverride',{})
 page.evaluate(f"(async()=>{{const t=await import('/theme.js');t.setTheme({json.dumps(original.get('theme','system'))});const value={json.dumps(original['stored'])};if(value===null)localStorage.removeItem('nodellm-theme');else localStorage.setItem('nodellm-theme',value);document.querySelector('#main-nav [data-view=chat]').click();}})()")
 assert page.evaluate("({theme:document.documentElement.dataset.theme,stored:localStorage.getItem('nodellm-theme')})")==original
 report.update(themeRestored=True,domFixturesRemoved=True);page.close();partial=folder/'report.json.partial';partial.write_text(json.dumps(report,indent=2)+'\n');partial.replace(folder/'report.json')
print(json.dumps({k:v for k,v in report.items() if k!='remote'}))
