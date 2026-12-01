"""Poll an isolated model run, approving only explicitly offered tools and answering fixture questions."""
import json
import time

def run(session,folder,name,prompt,tools,project=None):
    request={'messages':[{'role':'user','content':prompt}],'parameters':{'maximumTokens':2048,'thinkingEffort':'low','seed':7},'tools':tools}
    if project:request['project']=project
    started=time.monotonic();active=session.api('POST','/api/conversations/runs',request);identifier=active['id'];questions=[]
    while active['state'] not in ['COMPLETED','FAILED','CANCELLED','INTERRUPTED']:
        if time.monotonic()-started>420:
            session.api('DELETE','/api/conversations/runs/'+identifier);raise TimeoutError(name)
        if active.get('activeTool'):
            tool=session.api('GET','/api/tools/runs/'+active['activeTool']);assert tool['tool'] in tools
            if tool['state']=='WAITING_APPROVAL':session.native('POST','/api/admin/tool-approvals/'+tool['id'],{'allow':True})
            if tool['state']=='WAITING_INPUT':
                assert tool['tool']=='user.ask' and len(tool['questionChoices'])==3
                questions.append({'question':tool['arguments']['question'],'choices':tool['questionChoices'],'rawChoices':tool['arguments']['choices']})
                session.api('POST','/api/tools/runs/'+tool['id']+'/answer',{'answer':'Violet: fixture free-text answer'})
        time.sleep(.5);active=session.api('GET','/api/conversations/runs/'+identifier)
    ids={event['data']['runId'] for event in active.get('events',[]) if event['type']=='tool_start'}
    result={'request':request,'result':active,'tools':[session.api('GET','/api/tools/runs/'+i) for i in sorted(ids)],'questions':questions,'seconds':round(time.monotonic()-started,2)}
    (folder/(name+'.json')).write_text(json.dumps(result,indent=2))
    print(json.dumps({'task':name,'state':active['state'],'calls':active.get('calls'),'seconds':result['seconds'],'output':active.get('output')}),flush=True)
    assert active['state']=='COMPLETED',active.get('error');return result
