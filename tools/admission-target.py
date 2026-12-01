"""Real native request with injected reply loss, plus owner-scoped LAN conversation correlation."""
import json
from pathlib import Path
import sys
import subprocess
import time
import urllib.error
import uuid
ROOT=Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'tools/eval'))
from revision_session import Session
folder=ROOT/'build/admission-recovery/target';folder.mkdir(parents=True,exist_ok=True)
s=Session(folder,port=9393);report={'passed':False,'fixtureClientId':s.key['id']};native_id=None
try:
    assert not s.native('GET','/api/admin/node')['engineBusy'] and not s.native('GET','/api/admin/tool-approvals')['approvals']
    assert s.native('GET','/api/status').get('thermalStatus',-1)<3
    battery=subprocess.check_output(s.adb+['shell','dumpsys','battery'],text=True);temperature=int(battery.split('temperature:')[1].split()[0])/10
    assert temperature<43;report['batteryAtStartCelsius']=temperature
    test=s.page.evaluate("""(async()=>{
      const {JobSession}=await import('/job-session.js'),n=await import('/native.js');let posts=0,lookups=0,actual;
      const client=async(path,options={})=>{
        const reply=await n.request(options.method||'GET',path,options.body||'');const value=JSON.parse(reply.body);
        if(reply.status>=400)throw Object.assign(Error(value.message),{status:reply.status,code:value.code});
        if(options.method==='POST'){posts++;actual=value.id;throw Error('Injected loss of a real successful POST response');}
        if(path.startsWith('/api/admissions/'))lookups++;return value;
      };
      const session=new JobSession(client);await session.submit({prompt:'Receipt fixture: reply yes.',timeoutMillis:1000,parameters:{maximumTokens:8,thinkingEffort:'low'}});
      const result=await session.read();window.__admissionNative={id:session.id,requestId:session.requestId};
      return {...window.__admissionNative,posts,lookups,sameId:session.id===actual,state:result.state};
    })()""")
    native_id=test['id'];assert test['posts']==test['lookups']==1 and test['sameId']
    try:s.api('GET','/api/admissions/'+test['requestId']);raise AssertionError('Foreign receipt leaked')
    except urllib.error.HTTPError as error:assert error.code==404
    end=time.monotonic()+60
    while s.native('GET','/api/admin/node')['engineBusy']:assert time.monotonic()<end;time.sleep(.2)
    request=str(uuid.uuid4());data={'requestId':request,'prompt':'Receipt fixture: reply yes.','tools':[],'parameters':{'maximumTokens':8,'thinkingEffort':'low'}}
    original=s.api('POST','/api/conversations/runs',data) # A real server admission; emulate ignoring the response ID.
    receipt=s.api('GET','/api/admissions/'+request);assert receipt['state']=='ADMITTED' and receipt['id']==original['id'] and receipt['endpoint']=='/api/conversations/runs'
    try:s.api('POST','/api/conversations/runs',data);raise AssertionError('Duplicate admission accepted')
    except urllib.error.HTTPError as error:assert error.code==409
    foreign=s.page.evaluate("import('/native.js').then(n=>n.request('GET',%s,'')).then(r=>r.status)"%json.dumps('/api/admissions/'+request));assert foreign==404
    end=time.monotonic()+90
    while True:
        run=s.api('GET','/api/conversations/runs/'+receipt['id'])
        if run['state'] in ['COMPLETED','FAILED','CANCELLED','INTERRUPTED']:break
        assert time.monotonic()<end;time.sleep(.3)
    assert run['calls']==0 and run['steps']==1
    listed=s.api('GET','/api/conversations/runs')['runs'];assert all(item['id']==original['id'] for item in listed)
    report.update(passed=True,native=test,lanConversationSameId=True,duplicate409=True,owner404BothDirections=True,
        conversationState=run['state'],modelTurns=run['steps'],toolsExecuted=run['calls'],
        limits=['Injected reply loss after a real successful native POST','No process-kill recovery or numerical benchmark'])
finally:
    if native_id:
        s.page.evaluate("import('/native.js').then(n=>n.request('DELETE',%s,''))"%json.dumps('/api/jobs/'+native_id))
    s.close();(folder/'report.json').write_text(json.dumps(report,indent=2)+'\n')
print(json.dumps(report))
