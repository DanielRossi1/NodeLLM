"""Real Firefox: save correlation, lose real admission reply and lookup, reload, recover by GET only."""
import json
from pathlib import Path
import sys
import subprocess
import time
import uuid
ROOT=Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'tools/eval'))
from revision_session import Session
from firefox import Firefox
folder=ROOT/'build/admission-recovery/lan';folder.mkdir(parents=True,exist_ok=True)
owner=Session(folder,port=9394);browser=None;report={'passed':False,'fixtureClientId':owner.key['id']}
def login():
    browser.js("(()=>{document.querySelector('#api-key').value="+json.dumps(owner.key['secret'])+";document.querySelector('#login-form').requestSubmit();return true;})()")
    browser.wait("import('/api.js').then(a=>a.connected() && !document.querySelector('#login-dialog').open)")
    browser.wait("!document.querySelector('#chat-effort').disabled")
try:
    assert not owner.native('GET','/api/admin/node')['engineBusy'] and not owner.native('GET','/api/admin/tool-approvals')['approvals']
    assert owner.native('GET','/api/status').get('thermalStatus',-1)<3
    battery=subprocess.check_output(owner.adb+['shell','dumpsys','battery'],text=True);temperature=int(battery.split('temperature:')[1].split()[0])/10
    assert temperature<43;report['batteryAtStartCelsius']=temperature
    owner.api('PATCH','/api/profile',{'historyEnabled':True})
    browser=Firefox(folder,owner.url);login()
    title='Admission-'+str(uuid.uuid4())
    browser.js("""(()=>{
      const raw=fetch;window.__receiptTest={posts:0,actual:null,requestId:null};
      window.fetch=async(path,options={})=>{
        if(options.method==='POST' && ['/api/jobs','/api/conversations/runs'].includes(path)){
          const data=JSON.parse(options.body);data.parameters={...data.parameters,maximumTokens:8,thinkingEffort:'low'};
          if(path==='/api/conversations/runs')data.tools=[];else data.timeoutMillis=1500;
          const response=await raw(path,{...options,body:JSON.stringify(data)});const value=await response.json();
          if(!response.ok)throw Error('Fixture admission rejected: '+JSON.stringify(value));
          Object.assign(window.__receiptTest,{posts:window.__receiptTest.posts+1,actual:value.id,requestId:data.requestId,endpoint:path});
          throw Error('Injected loss of the real successful response');
        }
        if(String(path).startsWith('/api/admissions/'))throw Error('Injected lookup outage');
        return raw(path,options);
      };return true;
    })()""")
    browser.js("(()=>{document.querySelector('#prompt').value="+json.dumps(title)+";document.querySelector('#composer').requestSubmit();return true;})()")
    browser.wait("window.__receiptTest.posts===1 && import('/chat.js').then(c=>!c.busy())")
    lost=browser.js('window.__receiptTest');assert lost['actual'] and lost['requestId']
    chats=owner.api('GET','/api/chats')['chats'];assert len(chats)==1 and chats[0]['title'].startswith(title)
    chat_id=chats[0]['id'];snapshot=owner.api('GET','/api/chats/'+chat_id);rows=snapshot['messages']
    pending=rows[-1];assert pending['type']=='error' and pending['admissionId']==lost['requestId'] and not pending.get('runId') and not pending.get('jobId')
    assert 'not be sent again' in pending['text'];browser.screenshot('unconfirmed')
    owner.runs.add(lost['actual']) if lost['endpoint']=='/api/conversations/runs' else None
    before=owner.api('GET','/api/jobs')['jobs'];end=time.monotonic()+20
    while not before:assert time.monotonic()<end;time.sleep(.1);before=owner.api('GET','/api/jobs')['jobs']
    assert len(before)==1;ids={job['id'] for job in before}
    browser.reload(owner.url);login()
    browser.js("""(()=>{const raw=fetch;window.__recoveryCalls=[];window.fetch=(path,options={})=>{
      window.__recoveryCalls.push([path,options.method||'GET']);return raw(path,options);};return true;})()""")
    browser.js("import('/chat.js').then(c=>c.open("+json.dumps(chat_id)+")).then(()=>true)")
    browser.wait("import('/chat.js').then(c=>!c.busy())",seconds=100)
    recovered=owner.api('GET','/api/chats/'+chat_id)['messages'][-1]
    assert recovered.get('runId')==lost['actual'] or recovered.get('jobId')==lost['actual']
    assert 'admissionId' not in recovered
    calls=browser.js('window.__recoveryCalls');assert any(path=='/api/admissions/'+lost['requestId'] and method=='GET' for path,method in calls)
    assert not any(method=='POST' and path in ['/api/jobs','/api/conversations/runs'] for path,method in calls)
    after=owner.api('GET','/api/jobs')['jobs'];assert {job['id'] for job in after}==ids,'Reload admitted another generation'
    browser.screenshot('recovered')
    assert browser.js("import('/api.js').then(a=>a.request('/api/admin/models').then(()=>200,e=>e.status))")==403
    foreign=owner.page.evaluate("import('/native.js').then(n=>n.request('GET',%s,'')).then(r=>r.status)"%json.dumps('/api/admissions/'+lost['requestId']));assert foreign==404
    report.update(passed=True,browserVersion=browser.version,realPostReplyAndLookupLossInjected=True,
        correlationSavedBeforeReload=True,sameIdRecovered=lost['actual'],reopenOnlyGet=True,oneOriginalAdmission=True,
        owner404=True,clientAdmin403=True,originalEndpoint=lost['endpoint'],userChatId=chat_id,
        modelResultComplete=recovered.get('complete'),noModelQualityClaim=True)
finally:
    if browser:browser.close()
    owner.close();(folder/'report.json').write_text(json.dumps(report,indent=2)+'\n')
print(json.dumps(report))
