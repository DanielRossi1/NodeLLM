"""Target iteration for defects found in prolonged stress; exact fixture cleanup, no real preset changes."""
import base64
import json
import sys
import time
import uuid
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'tools/eval'))
from revision_session import Session
from revision_run import run
folder=ROOT/'build/revision-16/postfix/target-repeat';session=Session(folder,9383);report={'passed':False};native_questions=[];project=None
def completed(result,name):return any(tool['tool']==name and tool['state']=='COMPLETED' for tool in result['tools'])
def upload(text):
    data=text.encode();identifier=session.api('POST','/api/attachments',{'name':'pagination-'+str(uuid.uuid4())+'.txt','bytes':len(data)})['id']
    session.api('PUT',f'/api/attachments/{identifier}/content/0',{'base64':base64.b64encode(data).decode()})
    session.api('POST',f'/api/attachments/{identifier}/complete',{})
    for _ in range(150):
        meta=session.api('GET','/api/attachments/'+identifier)
        if meta['state']=='READY':return identifier
        time.sleep(.1)
    raise AssertionError(meta)
def pages(tool,arguments,expected):
    assembled='';offset=0;count=0
    while True:
        result=session.tool(tool,{**arguments,**({'offset':str(offset)} if count or tool=='documents.read' else {})})
        assert result['state']=='COMPLETED',result
        raw=result['result']['output'];page=json.loads(raw);assert len(raw)<=4096 and page['offset']==offset
        assembled+=page['text'];count+=1;following=page.get('nextOffset')
        if following is None:break
        assert following==len(assembled.encode('utf-16-le'))//2 and following>offset;offset=following
        assert count<80
    assert assembled==expected,(tool,len(assembled),len(expected));return count
try:
    assert not session.native('GET','/api/admin/node')['engineBusy'],'User inference is active'
    # Exact UTF-16 cursor reconstruction, including escaped characters and surrogate pairs.
    text=('<>&"\t😀 row\n'*600)+'FINAL: EXACT-7149\n';attachment=upload(text)
    report['documentPages']=pages('documents.read',{'id':attachment},text.strip())
    project=session.api('POST','/api/projects',{'title':'Postfix fixture '+str(uuid.uuid4())})['id']
    session.api('POST',f'/api/projects/{project}/files/write',{'path':'escaped.txt','content':text,'expectedVersion':0})
    report['projectPages']=pages('project.read_file',{'project':project,'path':'escaped.txt'},text)
    web=session.tool('web.fetch',{'url':'https://developer.android.com/reference/android/app/ActivityManager.MemoryInfo'})
    assert web['state']=='COMPLETED';first=json.loads(web['result']['output']);assert first['offset']==0 and first['nextOffset']>0
    web2=session.tool('web.fetch',{'url':first['url'],'offset':str(first['nextOffset'])})
    assert web2['state']=='COMPLETED' and json.loads(web2['result']['output'])['offset']==first['nextOffset'];report['webOptionalOffsetAndPaging']=True
    # Reproduce actual MiniCPM single-quoted array in the visible native dialog.
    question=session.native('POST','/api/tools/runs',{'tool':'user.ask','arguments':{'question':'Which colour do you prefer?','choices':"['Red', 'Green', 'Blue']"}})
    native_questions.append(question['id']);assert question['questionChoices']==['Red','Green','Blue']
    expression="(async()=>{const a=await import('/api.js'),q=await import('/user-question.js');window.__postfixQuestion=q.controller(a.sessionClient(),()=>true);await window.__postfixQuestion.open("+json.dumps(question['id'])+");})()"
    session.page.evaluate(expression)
    assert session.page.evaluate("document.querySelectorAll('.user-question input[type=radio]').length===3")
    session.page.evaluate("(()=>{const t=document.querySelector('#user-question-free');t.value='Violet';t.dispatchEvent(new Event('input'));document.querySelector('.user-question form').requestSubmit();})()")
    for _ in range(100):
        answered=session.native('GET','/api/tools/runs/'+question['id'])
        if answered['state']=='COMPLETED':break
        time.sleep(.1)
    assert answered['result']['output']=='Violet';report['relaxedArrayNativeDialog']=True
    session.page.evaluate('window.__postfixQuestion.dispose();delete window.__postfixQuestion')
    answer=run(session,folder,'model-question','Ask me my preferred colour using user.ask with Red, Green, Blue. After my answer, repeat it exactly.',['user.ask'])
    assert answer['questions'] and 'Violet' in answer['result']['output'] and completed(answer,'user.ask');report['modelQuestion']=True
    modeltext=('<>&" field\n'*240)+'ACCESS-CODE: CERULEAN-7149\n';document=upload(modeltext)
    answer=run(session,folder,'model-document',f'Read attachment {document} with documents.read starting at offset 0. Follow nextOffset until you find ACCESS-CODE. Report the exact code.',['documents.read'])
    assert 'CERULEAN-7149' in answer['result']['output'] and completed(answer,'documents.read');report['modelDocument']=True
    source='// Preserve this fixture note.\nfunction sumInclusive(n) {\n  let total = 0;\n  for (let i = 1; i < n; i++) total += i;\n  return total;\n}\nconsole.log(sumInclusive(10));\n'
    session.api('POST',f'/api/projects/{project}/files/write',{'path':'sum.js','content':source,'expectedVersion':0})
    answer=run(session,folder,'model-work','Fix the off-by-one bug in sum.js: sumInclusive(10) must print 55. First read the existing file, preserve its comment, then save the complete corrected sum.js to the project.',['project.read_file','project.write_file'],project)
    assert completed(answer,'project.read_file') and completed(answer,'project.write_file')
    saved=session.api('POST',f'/api/projects/{project}/files/read',{'path':'sum.js'})
    assert '// Preserve this fixture note.' in saved['content'] and saved['version']==2
    execution=session.tool('code.execute',{'code':saved['content']});assert execution['state']=='COMPLETED' and execution['result']['output'].strip()=='55',execution
    report['modelWorkReadWriteApprovedAndExecuted55']=True
    report['passed']=True
finally:
    try:
        for identifier in native_questions:session.native('DELETE','/api/tools/runs/'+identifier)
        if project:session.api('DELETE','/api/projects/'+project)
        session.page.evaluate('window.__postfixQuestion?.dispose();delete window.__postfixQuestion')
    finally:
        session.close();report['fixtureCleanup']=True;(folder/'report.json').write_text(json.dumps(report,indent=2))
print(json.dumps(report))
