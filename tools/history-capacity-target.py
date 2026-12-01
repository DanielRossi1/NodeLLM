"""Maximum record-count backup: one observed import timing, recovery-safe data only, no inference."""
import hashlib
import json
from pathlib import Path
import sys
import threading
import time
import urllib.request
import uuid
ROOT=Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'tools/eval'))
from revision_session import Session
folder=ROOT/'build/history-transfer/capacity';folder.mkdir(parents=True,exist_ok=True)
session=Session(folder,port=9388);report={'passed':False}
def api(method,path,data=None):
    request=urllib.request.Request(session.url+path,data=None if data is None else json.dumps(data).encode(),method=method,headers={'Content-Type':'application/json','Authorization':'Bearer '+session.key['secret']})
    with urllib.request.urlopen(request,context=session.context,timeout=180) as response:return json.load(response)
try:
    api('PATCH','/api/profile',{'historyEnabled':True})
    chats=[]
    for _ in range(2):
        identifier=str(uuid.uuid4());chats.append({'id':identifier,'familyId':identifier,'title':'Capacity-'+identifier,'updatedAt':1,'branchCreatedAt':1,'archived':False,'contextEdited':False,
            'messages':[{'type':'user' if i%2==0 else 'assistant','text':f'Row {i} 🚀'} for i in range(2048)]})
    text=json.dumps({'format':'nodellm-history','version':1,'exportedAt':1,'attachments':'notes-only','chats':chats,'projects':[]},ensure_ascii=False)
    start=api('POST','/api/history/import',{'bytes':len(text.encode()),'sha256':hashlib.sha256(text.encode()).hexdigest()});identifier=start['id'];offset=0
    for at in range(0,len(text),2500):
        piece=text[at:at+2500];reply=api('POST',f'/api/history/transfers/{identifier}/chunks',{'offset':offset,'text':piece});offset+=len(piece.encode('utf-16-le'))//2;assert reply['next']==offset
    outcome={}
    def commit():
        now=time.monotonic()
        try:outcome['result']=api('POST',f'/api/history/transfers/{identifier}/commit',{})
        except Exception as error:outcome['error']=str(error)
        outcome['seconds']=time.monotonic()-now
    worker=threading.Thread(target=commit);worker.start();time.sleep(.2)
    now=time.monotonic();session.native('GET','/api/profile');profile_seconds=time.monotonic()-now
    now=time.monotonic();api('GET','/api/profile');owner_seconds=time.monotonic()-now
    worker.join(timeout=180);assert not worker.is_alive() and 'result' in outcome,outcome
    copied=outcome['result'];assert copied['importedChats']==2
    for key in copied['chatIds']:
        header=api('GET','/api/chats/'+key);assert header['totalMessages']==2048
        assert api('GET',f'/api/chats/{key}/rows/2032')['messages'][-1]['text']=='Row 2047 🚀'
    assert not api('GET','/api/jobs')['jobs']
    api('DELETE',f'/api/history/transfers/{identifier}')
    report.update(passed=True,messages=4096,backupBytes=len(text.encode()),observedCommitSeconds=round(outcome['seconds'],3),concurrentMasterProfileSeconds=round(profile_seconds,3),sameOwnerProfileSeconds=round(owner_seconds,3),singleObservationNotBenchmark=True,noJobAdmission=True)
finally:
    (folder/'report.json').write_text(json.dumps(report,indent=2));session.close()
print(json.dumps(report))
