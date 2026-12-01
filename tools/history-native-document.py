"""Native SAF save/open roundtrip using only a UUID test document, then exact cleanup."""
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
import time
import uuid
import xml.etree.ElementTree as ET
ROOT=Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'tools/eval'))
from revision_session import Session
from history_fixture import cleanup
folder=ROOT/'build/history-transfer/native-document';folder.mkdir(parents=True,exist_ok=True)
session=Session(folder,port=9386);owned=[];report={'passed':False};saved=None;marker='SAF-'+str(uuid.uuid4())
def wait(expression):
    deadline=time.monotonic()+30
    while not session.page.evaluate(expression):assert time.monotonic()<deadline,expression;time.sleep(.15)
def tree():
    temporary='/data/local/tmp/nodellm-history-'+str(uuid.uuid4())+'.xml'
    try:
        subprocess.run(session.adb+['shell','uiautomator','dump',temporary],check=True,capture_output=True,timeout=20)
        xml=subprocess.check_output(session.adb+['exec-out','cat',temporary],text=True);(folder/'picker.xml').write_text(xml);return ET.fromstring(xml)
    finally:subprocess.run(session.adb+['shell','rm','-f',temporary],check=True)
def tap(node):
    bounds=list(map(int,re.findall(r'\d+',node.attrib['bounds'])));subprocess.run(session.adb+['shell','input','tap',str((bounds[0]+bounds[2])//2),str((bounds[1]+bounds[3])//2)],check=True)
def gesture(expression):
    page=session.page;page.sequence+=1;seq=page.sequence
    page._send({'id':seq,'method':'Runtime.evaluate','params':{'expression':expression,'userGesture':True}})
    while page._receive().get('id')!=seq:pass
try:
    chat=session.native('POST','/api/chats',{'title':marker,'messages':[{'type':'user','text':'Violet 🚀 · SAF backup fixture'}]});owned.append({'chatIds':[chat['id']]})
    page=session.page;page.evaluate("document.querySelector('#main-nav [data-view=profile]').click();document.querySelector('[data-preference-section=data]').click()")
    wait("!document.querySelector('#history-export').disabled")
    wait("[...document.querySelector('#history-export-scope').options].some(o=>o.value==="+json.dumps(chat['id'])+")")
    page.evaluate("document.querySelector('#history-export-scope').value="+json.dumps(chat['id']))
    assert page.evaluate("document.querySelector('#history-export-scope').value")==chat['id']
    page.evaluate("document.querySelector('#history-export').click()")
    time.sleep(2);nodes=list(tree().iter('node'))
    fields=[n for n in nodes if n.attrib.get('class')=='android.widget.EditText']
    assert fields,'No document filename field';filename=fields[0].attrib['text'];assert filename.startswith('nodellm-history-') and filename.endswith('.json')
    # Refuse a surprise provider/location: the fixture may only be created in local Downloads.
    assert any(n.attrib.get('text') in ['Downloads','Download','Scaricati'] for n in nodes),'Choose local Downloads for the fixture'
    save=next(n for n in nodes if n.attrib.get('text','').upper() in ['SAVE','SALVA'] and n.attrib.get('clickable')=='true')
    tap(save);wait("document.querySelector('#history-transfer-status').textContent==='Backup saved.'")
    paths=subprocess.check_output(session.adb+['shell','find','/sdcard/Download','-name',filename],text=True).splitlines()
    assert len(paths)==1; saved=paths[0]
    data=subprocess.check_output(session.adb+['exec-out','cat',saved]);backup=json.loads(data)
    assert len(backup['chats'])==1 and backup['chats'][0]['title']==marker
    local=folder/'saf-fixture.json';local.write_bytes(data);report['savedSha256']=hashlib.sha256(data).hexdigest()
    page.evaluate("window.__historyImported=null;window.addEventListener('nodellm:history-imported',e=>window.__historyImported=e.detail,{once:true})")
    wait("!document.querySelector('#history-import').disabled");gesture("document.querySelector('#history-import').click()")
    for _ in range(30):
        window=subprocess.check_output(session.adb+['shell','dumpsys','window'],text=True)
        if any('mCurrentFocus=' in line and 'com.android.documentsui/' in line for line in window.splitlines()):break
        time.sleep(.2)
    else:raise AssertionError('Native document picker did not open after user gesture')
    time.sleep(1);nodes=list(tree().iter('node'))
    candidates=[n for n in nodes if n.attrib.get('text')==filename];assert candidates,'Saved fixture not present in picker'
    tap(candidates[0]);wait("document.querySelector('#history-import-review').open")
    page.evaluate("document.querySelector('[data-import-confirm]').click()")
    wait('window.__historyImported!==null');result=page.evaluate('window.__historyImported');owned.append(result)
    assert result['importedChats']==1
    restored=session.native('GET',f"/api/chats/{result['chatIds'][0]}/rows/0")['messages'][0]
    assert restored['text']=='Violet 🚀 · SAF backup fixture'
    report.update(passed=True,systemCreateDocument=True,systemOpenDocument=True,exactFileRoundtrip=True,explicitImport=True)
finally:
    window=subprocess.check_output(session.adb+['shell','dumpsys','window'],text=True)
    for _ in range(3):
        window=subprocess.check_output(session.adb+['shell','dumpsys','window'],text=True)
        if not any('mCurrentFocus=' in line and 'com.android.documentsui/' in line for line in window.splitlines()):break
        subprocess.run(session.adb+['shell','input','keyevent','4'],check=True);time.sleep(.3)
    for item in reversed(owned):cleanup(session.native,item)
    if saved:subprocess.run(session.adb+['shell','rm',saved],check=True)
    (folder/'report.json').write_text(json.dumps(report,indent=2));session.close()
print(json.dumps(report))
