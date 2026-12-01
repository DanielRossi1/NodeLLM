"""Real native/LAN job expiry with bounded UUID fixtures; no presets or user chats changed."""
import hashlib
import json
from pathlib import Path
import subprocess
import sys
import time
import urllib.error
import uuid

ROOT=Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'tools/eval'))
from revision_session import Session
folder=ROOT/'build/job-deadlines/target';folder.mkdir(parents=True,exist_ok=True)
session=Session(folder,port=9391);report={'passed':False,'fixtureClientId':session.key['id']};owned_jobs=[];native_jobs=[]
def idle():return not session.native('GET','/api/admin/node')['engineBusy']
def wait_idle():
    deadline=time.monotonic()+90
    while not idle():assert time.monotonic()<deadline,'Runtime did not leave its slot';time.sleep(.1)
def unavailable(call):
    try:call();raise AssertionError('Expected owner 404')
    except urllib.error.HTTPError as error:assert error.code==404
try:
    assert idle() and not session.native('GET','/api/admin/tool-approvals')['approvals']
    status=session.native('GET','/api/status');thermal=status.get('thermalStatus')
    battery=subprocess.check_output(session.adb+['shell','dumpsys','battery'],text=True)
    temperature=int(battery.split('temperature:')[1].split()[0])/10
    assert temperature<43 and (thermal is None or thermal<3),"Wait for thermal conditions to improve"
    # The monitor is independent of clients: no GET to either job until both deadlines have passed.
    prompt='Deadline fixture '+str(uuid.uuid4())+': Write every integer from 1 to 1000, one per line. Do not summarize.'
    body={'prompt':prompt,'parameters':{'maximumTokens':1024,'thinkingEffort':'low'},'timeoutMillis':4000}
    started=time.monotonic();master=session.native('POST','/api/jobs',body);native_jobs.append(master['id'])
    deadline=time.monotonic()+2
    while True:
        snapshot=session.native('GET','/api/admin/queue')['jobs']
        running=next(item for item in snapshot if item['id']==master['id'])
        if running['state']=='RUNNING':break
        assert time.monotonic()<deadline;time.sleep(.03)
    child=session.api('POST','/api/jobs',{**body,'timeoutMillis':500});owned_jobs.append(child['id'])
    assert child['state']=='QUEUED','Fixture must actually wait behind the running native job'
    time.sleep(4.5)
    queued=session.api('GET','/api/jobs/'+child['id']);result=session.native('GET','/api/jobs/'+master['id'])
    for item,timeout in [(queued,500),(result,4000)]:
        assert item['state']=='INTERRUPTED' and item['deadlineExceeded'] and item['timeoutMillis']==timeout and item['remainingMillis']==0,item
        assert 'deadline exceeded' in item['error']
    assert queued['output']=='' and queued['outcome']['promptTokens']==0 and queued['outcome']['completionTokens']==0
    wait_idle();settled=session.native('GET','/api/jobs/'+master['id'])
    assert settled['state']=='INTERRUPTED' and settled['outcome']['reason']=='CANCELLED'
    assert settled['output']==result['output'],'Late output appended after expiry'
    unavailable(lambda:session.api('GET','/api/jobs/'+master['id']))
    foreign=session.page.evaluate("import('/native.js').then(n=>n.request('GET',%s,'')).then(r=>r.status)"%json.dumps('/api/jobs/'+child['id']))
    assert foreign==404
    # A native push follower receives the same terminal state, without a second admission.
    pushed=session.page.evaluate("import('/native.js').then(n=>new Promise((resolve,reject)=>{let last;n.watch(%s,d=>last=d).then(final=>resolve({...last,...final})).catch(reject);})).then(d=>({state:d.state,nextOffset:d.nextOffset,error:d.error}))"%json.dumps(master['id']))
    assert pushed['state']=='INTERRUPTED' and 'deadline exceeded' in pushed['error']
    # Strict public API bounds before admission.
    for value in [0,600001,1.25,'100',True,None]:
        try:session.api('POST','/api/jobs',{**body,'timeoutMillis':value});raise AssertionError('Invalid timeout admitted')
        except urllib.error.HTTPError as error:assert error.code==400
    own=session.api('GET','/api/jobs')['jobs'];assert {row['id'] for row in own}==set(owned_jobs),'Unexpected replay/admission'
    assert all(row['state']=='INTERRUPTED' for row in own)
    report.update(passed=True,model=session.native('GET','/api/capabilities')['models'][0]['id'],
        nativeDeadline=4000,queuedLanDeadline=500,unattendedSleepSeconds=4.5,nativeTerminalPush=pushed,
        queuedZeroTokens=True,partialTextPreserved=True,nativeOutputCharacters=len(settled['output']),
        nativeOutcome=settled['outcome'],owner404BothDirections=True,strictBounds=True,noReplay=True,
        engineIdleAfterCooperativeCancellation=True,elapsedSeconds=round(time.monotonic()-started,3),
        batteryStartCelsius=temperature,thermalAtStart=thermal,
        limitations=['Cancellation is cooperative; no forced teardown or hard real-time guarantee','No throughput/quality benchmark or numerical baseline'])
finally:
    for identifier in owned_jobs:
        try:session.api('DELETE','/api/jobs/'+identifier)
        except urllib.error.HTTPError as error:
            if error.code!=404:raise
    for identifier in native_jobs:
        session.page.evaluate("import('/native.js').then(n=>n.request('DELETE',%s,''))"%json.dumps('/api/jobs/'+identifier))
    wait_idle();(folder/'report.json').write_text(json.dumps(report,indent=2)+'\n');session.close()
print(json.dumps(report))
