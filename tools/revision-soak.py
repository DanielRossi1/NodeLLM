"""Bounded 45-minute real-model soak; paired tasks, isolated user, no preset changes."""
import argparse
import base64
import json
import re
import sys
import time
from pathlib import Path

ROOT=Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'tools/eval'))
from revision_session import Session

parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--report-dir',type=Path,default=Path('build/revision-16/soak-final'))
parser.add_argument('--minutes',type=float,default=45)
args=parser.parse_args();folder=ROOT/args.report_dir;session=Session(folder,9381)
report={'completed':False,'runs':[],'startedAt':time.time(),'protocol':'paired bounded task accuracy; not a general intelligence benchmark'}
def save():
    partial=folder/'report.json.partial';partial.write_text(json.dumps(report,indent=2));partial.replace(folder/'report.json')
def telemetry():
    status=session.native('GET','/api/status')
    return {key:value for key,value in status.items() if any(term in key.lower() for term in ['ram','memory','cpu','thermal','battery','pss','rss'])}
def run(name,prompt,tools,check):
    start=time.monotonic();before=telemetry();seen=[]
    item={'task':name,'toolsOffered':tools,'startedAt':time.time(),'telemetryBefore':before}
    request={'messages':[{'role':'user','content':prompt}],'parameters':{'maximumTokens':2048,'thinkingEffort':'low','seed':7},'tools':tools}
    active=session.api('POST','/api/conversations/runs',request);identifier=active['id'];first=None
    report['activeRun']={'id':identifier,'task':name};save()
    try:
        while active['state'] not in ['COMPLETED','FAILED','CANCELLED','INTERRUPTED']:
            assert time.monotonic()-start<360,'Per-task six-minute deadline'
            if first is None and (active.get('output') or active.get('activeTool')):first=time.monotonic()-start
            if active.get('activeTool'):
                tool=session.api('GET','/api/tools/runs/'+active['activeTool'])
                if tool['id'] not in [x['id'] for x in seen]:seen.append(tool)
                if tool['state']=='WAITING_APPROVAL':
                    assert tool['tool'] in tools
                    session.native('POST','/api/admin/tool-approvals/'+tool['id'],{'allow':True})
                if tool['state']=='WAITING_INPUT':
                    assert tool['tool']=='user.ask' and len(tool.get('questionChoices') or json.loads(tool['arguments']['choices']))==3
                    session.api('POST','/api/tools/runs/'+tool['id']+'/answer',{'answer':'Violet: fixture free-text answer'})
            time.sleep(.7);active=session.api('GET','/api/conversations/runs/'+identifier)
        identifiers={tool['id'] for tool in seen}|{event['data']['runId'] for event in active.get('events',[]) if event['type']=='tool_start'}
        final=[session.api('GET','/api/tools/runs/'+identifier) for identifier in sorted(identifiers)]
        output=active.get('output','');quality=check(output,final)
        item.update(state=active['state'],finishReason=active.get('finishReason'),qualityPassed=quality,
                    error=active.get('error'),seconds=round(time.monotonic()-start,2),firstObservedSeconds=first,
                    promptTokens=active.get('promptTokens'),completionTokens=active.get('completionTokens'),
                    calls=active.get('calls'),toolStates=[{'tool':t['tool'],'state':t['state'],'error':t.get('error')} for t in final])
        (folder/f'{len(report["runs"]):03}-{name}.json').write_text(json.dumps({'request':request,'result':active,'tools':final},indent=1))
    except Exception as error:
        session.api('DELETE','/api/conversations/runs/'+identifier);item.update(error=str(error),qualityPassed=False,seconds=round(time.monotonic()-start,2))
    item['telemetryAfter']=telemetry();report.pop('activeRun',None);report['runs'].append(item);save();print(json.dumps({k:v for k,v in item.items() if not k.startswith('telemetry')}),flush=True)

try:
    report['batteryAtStart']=__import__('subprocess').check_output(session.adb+['shell','dumpsys','battery'],text=True)
    report['lowPowerMode']=__import__('subprocess').check_output(session.adb+['shell','settings','get','global','low_power'],text=True).strip()
    assert not session.native('GET','/api/admin/node')['engineBusy'],'Wait for the user’s active response to finish'
    report['hardware']=session.native('GET','/api/status')['hardware'];node=session.native('GET','/api/admin/node');report['threads']=node['threads']
    report['capabilities']=session.api('GET','/api/capabilities');report['tools']=session.api('GET','/api/tools')
    text=('Independent fixture filler line.\n'*180)+'\nACCESS-CODE: CERULEAN-7149\n'
    data=text.encode();attachment=session.api('POST','/api/attachments',{'name':'soak-document.txt','bytes':len(data)})['id']
    session.api('PUT',f'/api/attachments/{attachment}/content/0',{'base64':base64.b64encode(data).decode()})
    session.api('POST',f'/api/attachments/{attachment}/complete',{})
    for _ in range(100):
        prepared=session.api('GET','/api/attachments/'+attachment)
        if prepared['state']=='READY':break
        time.sleep(.1)
    assert prepared['state']=='READY',prepared
    completed=lambda name:lambda output,tools:any(t['tool']==name and t['state']=='COMPLETED' for t in tools)
    numeric=lambda output,tools:bool(re.search(r'\b97406784\b',output.replace(',','').replace(' ','')))
    cases=[('arithmetic-bare','Calculate 123456 × 789 exactly. Reply with the integer only.',[],numeric),
           ('arithmetic-code','Use code.execute to calculate 123456 * 789 exactly, print it, then report the result.',['code.execute'],lambda o,t:numeric(o,t) and completed('code.execute')(o,t)),
           ('quoted-csv','Count data rows and sum amount in this CSV. Quoted commas belong to fields: name,amount\n"Smith, Jo",12\n"Li",8\n"A, B",5\nReturn the number of data rows and the sum of amount.',[],lambda o,t:'25' in o and '3' in o),
           ('csv-assisted','Read the data-analysis skill. Parse with data.csv and compute with code.execute in JavaScript the sum of amount from CSV: name,amount\n"Smith, Jo",12\n"Li",8\n"A, B",5\nPrint row count and total.',['skills.read','data.csv','code.execute'],lambda o,t:'25' in o and '3' in o and completed('code.execute')(o,t)),
           ('document-tool',f'Read documents.read attachment {attachment} at offset 4000 then 5000 if necessary. Report the ACCESS-CODE exactly.',['documents.read'],lambda o,t:'CERULEAN-7149' in o and completed('documents.read')(o,t)),
           ('question-tool','Ask me my preferred colour with user.ask. Supply exactly three choices: Red, Green, Blue. After my answer, repeat my exact answer.',['user.ask'],lambda o,t:'Violet' in o and completed('user.ask')(o,t)),
           ('web-tools','Use web.search to find the official Android ActivityManager.MemoryInfo documentation. Then read the official HTTPS page with web.fetch. Explain availMem briefly and cite the URL.',['web.search','web.fetch'],lambda o,t:'developer.android.com' in o and completed('web.search')(o,t) and completed('web.fetch')(o,t)),
           ('python-tool','Use python.execute to compute sum(i*i for i in range(1,101)). Print and report the exact integer.',['python.execute'],lambda o,t:'338350' in o and completed('python.execute')(o,t))]
    base=cases
    def variants(cycle):
        a,b=123456+37*cycle,789+11*cycle;product=a*b;n=100+3*cycle;squares=n*(n+1)*(2*n+1)//6
        exact=lambda output,tools:bool(re.search(r'\b'+str(product)+r'\b',output.replace(',','').replace(' ','')))
        values=[12+cycle,8+cycle,5+cycle];total=sum(values)
        csv='name,amount\n"Smith, Jo",'+str(values[0])+'\n"Li",'+str(values[1])+'\n"A, B",'+str(values[2])
        count=lambda output,tools:bool(re.search(r'\b(?:3|three)\b',output,re.I)) and bool(re.search(r'\b'+str(total)+r'\b',output.replace(',','')))
        report.setdefault('variants',{})[cycle]={'a':a,'b':b,'product':product,'csvTotal':total,'sumSquaresN':n,'sumSquares':squares}
        current=list(base)
        current[0]=('arithmetic-bare',f'Calculate {a} × {b} exactly. Reply with the integer only.',[],exact)
        current[1]=('arithmetic-code',f'Use code.execute to calculate {a} * {b} exactly, print it, then report the result.',['code.execute'],lambda o,t:exact(o,t) and completed('code.execute')(o,t))
        current[2]=('quoted-csv','Count data rows and sum amount in CSV. Quoted commas belong to fields. Return data row count and sum:\n'+csv,[],count)
        current[3]=('csv-assisted','Read data-analysis with skills.read. Parse this CSV with data.csv, then use code.execute in JavaScript to compute data row count and total amount:\n'+csv,['skills.read','data.csv','code.execute'],lambda o,t:count(o,t) and completed('data.csv')(o,t) and completed('code.execute')(o,t))
        current[7]=('python-tool',f'Use python.execute to compute sum(i*i for i in range(1,{n+1})). Print and report the exact integer.',['python.execute'],lambda o,t:bool(re.search(r'\b'+str(squares)+r'\b',o.replace(',',''))) and completed('python.execute')(o,t))
        return current
    deadline=time.monotonic()+args.minutes*60;index=0
    while time.monotonic()<deadline and index<192:
        raw=__import__('subprocess').check_output(session.adb+['shell','dumpsys','battery'],text=True)
        temperature=int(re.search(r'temperature:\s*(\d+)',raw)[1])/10
        thermal=session.native('GET','/api/status').get('thermalStatus',-1)
        if temperature>=43 or thermal>=3:
            report.setdefault('thermalPauses',[]).append({'time':time.time(),'batteryCelsius':temperature,'thermalStatus':thermal});save();time.sleep(30);continue
        cases=variants(index//len(base));run(*cases[index%len(cases)]);index+=1
    report.update(completed=True,endedAt=time.time(),durationMinutes=(time.time()-report['startedAt'])/60,
                  nonCompletedRuns=sum(r.get('state')!='COMPLETED' for r in report['runs']),qualityPasses=sum(r['qualityPassed'] for r in report['runs']))
finally:
    try:session.close();report['fixtureCleanup']=True
    finally:save()
print(json.dumps({k:v for k,v in report.items() if k not in ['runs','tools','capabilities']}))
