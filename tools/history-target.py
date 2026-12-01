"""Target history protocol/owner/Work roundtrip and native responsive review, with exact fixture cleanup."""
import base64
import json
from pathlib import Path
import sys
import time
import urllib.error
import uuid
ROOT=Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'tools/eval'))
from revision_session import Session
from history_fixture import fixture,export,restore,cleanup
folder=ROOT/'build/history-transfer/target';folder.mkdir(parents=True,exist_ok=True)
session=Session(folder,port=9384);master=[];report={'passed':False};marker='History-'+str(uuid.uuid4())
def wait(expression):
    deadline=time.monotonic()+40
    while not session.page.evaluate(expression):
        assert time.monotonic()<deadline,expression;time.sleep(.15)
def capture(name):
    page=session.page;page.sequence+=1;seq=page.sequence;page._send({'id':seq,'method':'Page.captureScreenshot','params':{'format':'png'}})
    while True:
        reply=page._receive()
        if reply.get('id')==seq:break
    (folder/(name+'.png')).write_bytes(base64.b64decode(reply['result']['data']))
try:
    original=session.native('GET','/api/profile');session.api('PATCH','/api/profile',{'historyEnabled':True})
    own=fixture(session.native,marker);master.append(own)
    text=export(session.native,own['chatId']);data=json.loads(text);assert len(data['chats'])==2 and len(data['projects'])==1
    assert all('runId' not in row and 'toolRunId' not in row and 'attachments' not in row for chat in data['chats'] for row in chat['messages'])
    tool=data['chats'][0]['messages'][3]['toolDetails'];assert tool['approval']=='UNRESOLVED' and tool['state']=='INTERRUPTED'
    copied=restore(session.api,text);assert copied['importedChats']==2 and copied['importedProjects']==1
    for identifier in own['chatIds']:
        try:session.api('GET','/api/chats/'+identifier);raise AssertionError('Client read master chat')
        except urllib.error.HTTPError as error:assert error.code==404
    for identifier in copied['chatIds']:
        reply=session.page.evaluate(f"import('/api.js').then(a=>a.request('/api/chats/{identifier}').then(()=>200,e=>e.status))")
        assert reply==404
    second=export(session.api,copied['chatIds'][0]);check=json.loads(second)
    assert len(check['chats'])==2 and all(c['archived'] for c in check['chats'])
    assert check['projects'][0]['files'][0]['content']=='return 55; // 🚀\n'
    assert all(c['projectId']==check['projects'][0]['id'] for c in check['chats'])
    single=json.loads(export(session.native,own['chatIds'][1],True));assert len(single['chats'])==1 and 'parentId' not in single['chats'][0]
    session.api('PATCH','/api/profile',{'historyEnabled':False})
    try:restore(session.api,text);raise AssertionError('History off accepted import')
    except urllib.error.HTTPError as error:assert error.code==409
    report.update(protocolRoundtrip=True,allVersionsAndWork=True,singleVersionExport=True,owner404BothWays=True,historyOffBlocked=True,toolHistoryInert=True,unicodeAndEscaping=True)
    page=session.page;theme=page.evaluate('localStorage.getItem("nodellm-theme")')
    page.evaluate("document.querySelector('#main-nav [data-view=profile]').click();document.querySelector('[data-preference-section=data]').click()")
    wait("!document.querySelector('#history-export').disabled")
    assert page.evaluate("document.querySelector('#history-export-versions').disabled")
    for width in [320,390,1024]:
        page.sequence+=1;seq=page.sequence;page._send({'id':seq,'method':'Emulation.setDeviceMetricsOverride','params':{'width':width,'height':850,'deviceScaleFactor':1,'mobile':True}})
        while page._receive().get('id')!=seq:pass
        for mode in ['light','dark']:
            page.evaluate(f"import('/theme.js').then(t=>t.setTheme('{mode}'))")
            assert page.evaluate('document.documentElement.scrollWidth<=innerWidth'),width
            capture(f'data-{width}-{mode}')
    page.evaluate("import('/theme.js').then(t=>t.setTheme("+json.dumps(theme or 'system')+"))")
    page.sequence+=1;seq=page.sequence;page._send({'id':seq,'method':'Emulation.clearDeviceMetricsOverride','params':{}})
    while page._receive().get('id')!=seq:pass
    # Exercise actual UI preview/import from a browser File; system picker save is a separate test.
    page.evaluate("window.__historyImported=null;window.addEventListener('nodellm:history-imported',e=>window.__historyImported=e.detail,{once:true})")
    page.evaluate("(()=>{const input=document.querySelector('#history-import-file'),dt=new DataTransfer();dt.items.add(new File(["+json.dumps(text)+"],'history-fixture.json',{type:'application/json'}));input.files=dt.files;input.dispatchEvent(new Event('change'));})()")
    wait("document.querySelector('#history-import-review').open")
    before=len(session.native('GET','/api/chats')['chats'])
    assert session.page.evaluate("document.querySelector('[data-import-summary]').textContent.includes('2 conversation')")
    assert len(session.native('GET','/api/chats')['chats'])==before
    capture('import-review');page.evaluate("document.querySelector('[data-import-confirm]').click()")
    wait("window.__historyImported!==null");ui=page.evaluate('window.__historyImported');master.append(ui)
    assert ui['importedChats']==2 and len(session.native('GET','/api/chats')['chats'])==before+2
    report.update(nativeUiPreviewExplicitCommit=True,trueViewports=[320,390,1024],themes=['light','dark'],passed=True)
finally:
    for owned in reversed(master):cleanup(session.native,owned)
    if 'original' in locals():assert session.native('GET','/api/profile')==original
    session.native('GET','/api/admin/queue')
    (folder/'report.json').write_text(json.dumps(report,indent=2));session.close()
print(json.dumps(report))
