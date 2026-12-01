"""Model question schema iteration: preserve strict arguments and verify both real question prompts."""
import base64
import json
import sys
import time
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'tools/eval'))
from revision_session import Session
from revision_run import run
folder=ROOT/'build/revision-16/postfix/target-question';session=Session(folder,9385);report={'passed':False}
def completed(result,name):return any(tool['tool']==name and tool['state']=='COMPLETED' for tool in result['tools'])
try:
    for _ in range(240):
        if session.api('GET','/api/capabilities').get('runtimeReady'):break
        time.sleep(.5)
    assert session.api('GET','/api/capabilities').get('runtimeReady') and not session.native('GET','/api/admin/node')['engineBusy']
    for name,prompt in [
        ('question-concise','Ask me my preferred colour using user.ask with Red, Green, Blue. After my answer, repeat it exactly.'),
        ('question-soak','Ask me my preferred colour with user.ask. Supply exactly three choices: Red, Green, Blue. After my answer, repeat my exact answer.')]:
        answer=run(session,folder,name,prompt,['user.ask'])
        assert answer['questions'] and completed(answer,'user.ask') and 'Violet' in answer['result']['output']
        report[name]={'dialogueCompleted':True,'exactEcho':answer['result']['output'].strip()=='Violet: fixture free-text answer','calls':answer['result']['calls']}
    text='INVOICE-CODE: CERULEAN-7149';data=text.encode()
    attachment=session.api('POST','/api/attachments',{'name':'question-iteration-document.txt','bytes':len(data)})['id']
    session.api('PUT',f'/api/attachments/{attachment}/content/0',{'base64':base64.b64encode(data).decode()});session.api('POST',f'/api/attachments/{attachment}/complete',{})
    for _ in range(100):
        if session.api('GET','/api/attachments/'+attachment)['state']=='READY':break
        time.sleep(.1)
    answer=run(session,folder,'model-document',f'Read attachment {attachment} with documents.read at offset 0 and report INVOICE-CODE exactly.',['documents.read'])
    assert 'CERULEAN-7149' in answer['result']['output'] and completed(answer,'documents.read');report['modelDocument']=True
    health=session.native('GET','/api/status');report['healthAfter']={key:health[key] for key in ['thermalStatus','batteryTemperatureC','processRssBytes']}
    report['passed']=True
finally:session.close();report['fixtureCleanup']=True;(folder/'report.json').write_text(json.dumps(report,indent=2))
print(json.dumps(report))
