"""Repeat real Work repair after enforcing the documented standalone tool-call format."""
import base64
import json
import sys
import time
import uuid
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'tools/eval'))
from revision_session import Session
from revision_run import run
folder=ROOT/'build/revision-16/postfix/target-arguments';session=Session(folder,9384);project=None;report={'passed':False}
def completed(result,name):return any(tool['tool']==name and tool['state']=='COMPLETED' for tool in result['tools'])
try:
    for _ in range(240):
        if session.api('GET','/api/capabilities').get('runtimeReady'):break
        time.sleep(.5)
    assert session.api('GET','/api/capabilities').get('runtimeReady'),'Model restore did not finish'
    health=session.native('GET','/api/status');report['healthBefore']={key:health[key] for key in ['thermalStatus','batteryTemperatureC','processRssBytes']}
    assert health['thermalStatus']<3 and not session.native('GET','/api/admin/node')['engineBusy']
    project=session.api('POST','/api/projects',{'title':'Protocol fixture '+str(uuid.uuid4())})['id']
    source='// Preserve this fixture note.\nfunction sumInclusive(n) {\n  let total = 0;\n  for (let i = 1; i < n; i++) total += i;\n  return total;\n}\nconsole.log(sumInclusive(10));\n'
    session.api('POST',f'/api/projects/{project}/files/write',{'path':'sum.js','content':source,'expectedVersion':0})
    result=run(session,folder,'model-work','Fix the off-by-one bug in sum.js: sumInclusive(10) must print 55. First read the existing file, preserve its comment, then save the complete corrected sum.js to the project.',['project.read_file','project.write_file'],project)
    assert completed(result,'project.read_file') and completed(result,'project.write_file')
    saved=session.api('POST',f'/api/projects/{project}/files/read',{'path':'sum.js'})
    assert '// Preserve this fixture note.' in saved['content'] and saved['version']==2
    execution=session.tool('code.execute',{'code':saved['content']});assert execution['state']=='COMPLETED' and execution['result']['output'].strip()=='55',execution
    (folder/'execution.json').write_text(json.dumps(execution,indent=2));report['readApprovedWriteSavedVersion2AndExecuted55']=True
    answer=run(session,folder,'model-question','Ask me my preferred colour using user.ask with Red, Green, Blue. After my answer, repeat it exactly.',['user.ask'])
    assert answer['questions'] and 'Violet' in answer['result']['output'] and completed(answer,'user.ask')
    report['modelQuestionReachedAndResumed']=True;report['modelQuestionExactEcho']=answer['result']['output'].strip()=='Violet: fixture free-text answer'
    text='INVOICE-CODE: CERULEAN-7149';data=text.encode()
    attachment=session.api('POST','/api/attachments',{'name':'protocol-'+str(uuid.uuid4())+'.txt','bytes':len(data)})['id']
    session.api('PUT',f'/api/attachments/{attachment}/content/0',{'base64':base64.b64encode(data).decode()});session.api('POST',f'/api/attachments/{attachment}/complete',{})
    for _ in range(100):
        if session.api('GET','/api/attachments/'+attachment)['state']=='READY':break
        time.sleep(.1)
    answer=run(session,folder,'model-document',f'Read attachment {attachment} with documents.read at offset 0 and report INVOICE-CODE exactly.',['documents.read'])
    assert 'CERULEAN-7149' in answer['result']['output'] and completed(answer,'documents.read');report['modelDocument']=True
    health=session.native('GET','/api/status');report['healthAfter']={key:health[key] for key in ['thermalStatus','batteryTemperatureC','processRssBytes']}
    report['passed']=True
finally:
    try:
        if project:session.api('DELETE','/api/projects/'+project)
    finally:session.close();report['fixtureCleanup']=True;(folder/'report.json').write_text(json.dumps(report,indent=2))
print(json.dumps(report))
