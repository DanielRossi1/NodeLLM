"""Native packaged session guard and Firefox Stop while a real correlation save reply is held."""
import json
from pathlib import Path
import sys
import uuid
ROOT=Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'tools/eval'))
from revision_session import Session
from firefox import Firefox
folder=ROOT/'build/lifecycle-stop/stop';folder.mkdir(parents=True,exist_ok=True)
owner=Session(folder,port=9396);browser=None;report={'passed':False,'fixtureClientId':owner.key['id']}
def login():
    browser.js("(()=>{document.querySelector('#api-key').value="+json.dumps(owner.key['secret'])+";document.querySelector('#login-form').requestSubmit();return true;})()")
    browser.wait("import('/api.js').then(a=>a.connected() && !document.querySelector('#login-dialog').open)")
    browser.wait("!document.querySelector('#chat-effort').disabled")
try:
    assert not owner.native('GET','/api/admin/node')['engineBusy'] and not owner.native('GET','/api/admin/tool-approvals')['approvals']
    native=owner.page.evaluate("""(async()=>{const J=(await import('/job-session.js')).JobSession,C=(await import('/conversation-session.js')).ConversationSession;let calls=0;const outcomes=[];
      for(const Type of [J,C]){const s=new Type(async()=>{calls++;throw Error('Unexpected dispatch');});await s.cancel();try{await s.submit({prompt:'Never admit'});throw Error('Stop was ignored');}catch(e){if(!/cancelled before admission/i.test(e.message))throw e;outcomes.push(e.message);}}
      return {calls,outcomes};})()""");assert native['calls']==0 and len(native['outcomes'])==2
    owner.api('PATCH','/api/profile',{'historyEnabled':True});browser=Firefox(folder,owner.url);login()
    browser.js("""(()=>{const raw=fetch;window.__stop={posts:0,lookups:0,held:false,released:false};
      window.fetch=async(path,options={})=>{
        if(['/api/jobs','/api/conversations/runs'].includes(path) && options.method==='POST'){window.__stop.posts++;throw Error('Unexpected inference POST');}
        if(String(path).startsWith('/api/admissions/'))window.__stop.lookups++;
        const response=await raw(path,options);
        if(!window.__stop.released && ['POST','PUT'].includes(options.method) && String(path).startsWith('/api/chats') && JSON.parse(options.body).messages?.at(-1)?.admissionId){
          window.__stop.held=true;await new Promise(resolve=>window.__stop.release=resolve);
        }return response;
      };return true;})()""")
    title='Stop-before-POST-'+str(uuid.uuid4())
    browser.js("(()=>{document.querySelector('#prompt').value="+json.dumps(title)+";document.querySelector('#composer').requestSubmit();return true;})()")
    browser.wait('window.__stop.held');assert owner.api('GET','/api/jobs')['jobs']==[]
    browser.js("(()=>{document.querySelector('#stop-generation').click();window.__stop.released=true;window.__stop.release();return true;})()")
    browser.wait("import('/chat.js').then(c=>!c.busy())")
    counters=browser.js('({posts:window.__stop.posts,lookups:window.__stop.lookups})');assert counters=={'posts':0,'lookups':0}
    chats=owner.api('GET','/api/chats')['chats'];assert len(chats)==1;chat_id=chats[0]['id']
    row=owner.api('GET','/api/chats/'+chat_id)['messages'][-1];assert row['text']=='Request cancelled before admission.' and 'admissionId' not in row
    assert owner.api('GET','/api/jobs')['jobs']==[] and owner.api('GET','/api/conversations/runs')['runs']==[]
    browser.screenshot('stop-before-post')
    browser.reload(owner.url);login()
    browser.js("(()=>{const raw=fetch;window.__reopened=[];window.fetch=(p,o={})=>{window.__reopened.push([p,o.method||'GET']);return raw(p,o);};return true;})()")
    browser.js("import('/chat.js').then(c=>c.open("+json.dumps(chat_id)+")).then(()=>true)")
    browser.wait("import('/chat.js').then(c=>!c.busy())")
    calls=browser.js('window.__reopened');assert not any(p.startswith('/api/admissions/') or m=='POST' and p in ['/api/jobs','/api/conversations/runs'] for p,m in calls)
    report.update(passed=True,nativePackagedGuard=native,browserVersion=browser.version,realCorrelationSaveHeld=True,
        stopBeforePostZeroAdmissions=True,noReceiptLookup=True,noJobOrRun=True,cancelledRecordHasNoOperationalId=True,reloadInert=True)
finally:
    if browser:browser.close()
    owner.close();(folder/'report.json').write_text(json.dumps(report,indent=2)+'\n')
print(json.dumps(report))
