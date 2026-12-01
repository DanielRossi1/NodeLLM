"""Verify master-only activity observations and model guards using isolated, non-executing tool waits."""
import json
from pathlib import Path
import subprocess
import sys
import time
import urllib.error
ROOT=Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'tools/eval'))
from revision_session import Session
folder=ROOT/'build/global-activity/target';folder.mkdir(parents=True,exist_ok=True)
s=Session(folder,port=9399);report={'passed':False,'fixtureClientId':s.key['id']}
def native_reply(method,path,body=None):
    expr="import('/native.js').then(n=>n.request(%s,%s,%s,120000)).then(r=>({status:r.status,data:JSON.parse(r.body||'null')}))"
    return s.page.evaluate(expr%(json.dumps(method),json.dumps(path),json.dumps(''if body is None else json.dumps(body))))
def snapshot():return s.native('GET','/api/admin/node')
def wait_idle():
    end=time.monotonic()+10
    while snapshot()['activity']['busy']:
        assert time.monotonic()<end;time.sleep(.05)
try:
    node=snapshot();assert not node['activity']['busy'] and not node['engineBusy']
    assert set(node['activity'])=={'busy','inference','conversations','tools','model'}
    try:s.api('GET','/api/admin/node');raise AssertionError('Client reached master diagnostics')
    except urllib.error.HTTPError as error:assert error.code==403
    models=s.native('GET','/api/admin/models');active=models['active'];assert active
    preset=s.native('GET',f'/api/admin/models/{active}/preset')
    question=s.api('POST','/api/tools/runs',{'tool':'user.ask','arguments':{'question':'Activity fixture: do not answer','choices':'["One","Two","Three"]'}})
    assert question['state']=='WAITING_INPUT'
    state=snapshot();assert not state['engineBusy'] and state['activity']=={'busy':True,'inference':False,'conversations':False,'tools':True,'model':False}
    checks=[('PUT',f'/api/admin/models/{active}/preset',preset),('PUT','/api/admin/system-prompt',{'systemPrompt':preset['systemPrompt']}),
        ('POST','/api/admin/model/reload',{}),('POST',f'/api/admin/models/{active}/load',{}),('POST','/api/admin/models/unload',{}),('POST','/api/admin/model/pick',{})]
    blocked=[]
    for method,path,body in checks:
        result=native_reply(method,path,body);assert result['status']==409 and result['data']['code']=='NODE_BUSY',(path,result)
        blocked.append({'method':method,'path':path,'status':409,'code':'NODE_BUSY'})
    assert s.native('GET','/api/admin/models')['active']==active and s.native('GET',f'/api/admin/models/{active}/preset')==preset
    with(folder/'preflight-expected-rejection.log').open('w')as output:
        probe=subprocess.run(['python3',str(ROOT/'tools/english-ui-smoke.py'),'--preflight','--report-dir','build/global-activity/native'],stdout=output,stderr=subprocess.STDOUT)
    log=(folder/'preflight-expected-rejection.log').read_text()
    assert probe.returncode!=0 and 'A conversation, question, tool or model operation is active' in log
    s.api('DELETE','/api/tools/runs/'+question['id']);wait_idle()
    rules=snapshot()['toolRules']
    approval=None
    if rules.get('code.execute')=='ASK':
        approval=s.api('POST','/api/tools/runs',{'tool':'code.execute','arguments':{'code':'throw new Error("must not execute")'}})
        assert approval['state']=='WAITING_APPROVAL'
        state=snapshot();assert state['activity']['busy'] and state['activity']['tools'] and not state['engineBusy']
        result=native_reply('POST','/api/admin/models/unload',{});assert result['status']==409 and result['data']['code']=='NODE_BUSY'
        s.api('DELETE','/api/tools/runs/'+approval['id']);wait_idle()
    assert not snapshot()['activity']['busy']
    report.update(passed=True,questionVisibleWhileEngineIdle=True,masterOnly403=True,snapshotBooleanKeysOnly=True,
        modelChangesBlocked=blocked,approvalVisibleWhileEngineIdle=approval is not None,approvalExecuted=False,
        preflightRefusedQuestion=True,returnedIdleAfterOwnCancellation=True,newInferenceAdmissions=0,limits=['Direct tool wait target test; orchestration and draining workers covered by host fixtures','Observation is not an atomic maintenance lease'])
finally:
    try:s.close()
    finally:(folder/'report.json').write_text(json.dumps(report,indent=2)+'\n')
print(json.dumps(report))
