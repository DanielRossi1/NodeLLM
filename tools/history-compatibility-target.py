"""Final APK: roundtrip only one newly created UUID fixture, never the real user's history."""
import json
from pathlib import Path
import subprocess
import sys
import time
import uuid
ROOT=Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'tools/eval'))
from revision_session import Session
from history_fixture import export,restore
folder=ROOT/'build/history-transfer/compatibility';folder.mkdir(parents=True,exist_ok=True)
session=Session(folder,port=9389);report={'passed':False}
try:
    assert session.user.startswith('revision-soak-');uuid.UUID(session.user.removeprefix('revision-soak-'))
    session.api('PATCH','/api/profile',{'historyEnabled':True})
    title='Legacy-'+str(uuid.uuid4())+'\nSecond line 🚀'
    original=session.api('POST','/api/chats',{'title':title,'messages':[{'type':'user','text':'Keep exact text 🚀','attachmentNotes':[{'name':' ','bytes':1}]}]})
    text=export(session.api,original['id']);data=json.loads(text)
    assert len(data['chats'])==1 and data['chats'][0]['id']==original['id'] and data['chats'][0]['title']==title
    imported=restore(session.api,text);copied=session.api('GET','/api/chats/'+imported['chatIds'][0])
    assert copied['title']==title and copied['id']!=original['id']
    rows=session.api('GET',f"/api/chats/{copied['id']}/rows/0")['messages'];assert rows[0]['text']=='Keep exact text 🚀' and rows[0]['attachmentNotes'][0]['name']==' '
    session.page.evaluate("document.querySelector('#main-nav [data-view=profile]').click();document.querySelector('[data-preference-section=data]').click()")
    deadline=time.monotonic()+30
    while not session.page.evaluate("!!document.querySelector('#history-export-versions') && !document.querySelector('#history-export').disabled"):
        assert time.monotonic()<deadline;time.sleep(.1)
    session.page.evaluate("document.querySelector('#main-nav [data-view=chat]').click()")
    installed=subprocess.check_output(session.adb+['shell','pm','path','nodellm.android'],text=True).strip().split(':',1)[1]
    digest=subprocess.check_output(session.adb+['shell','sha256sum',installed],text=True).split()[0]
    assert digest==json.loads((ROOT/'build/history-transfer/artifacts.json').read_text())['apkSha256']
    report.update(passed=True,apkSha256=digest,onlyCreatedFixtureExported=True,multilineTitleExact=True,legacyDisplayNotesExact=True,newIds=True,nativeControlsPresent=True,noJobAdmission=not session.api('GET','/api/jobs')['jobs'])
finally:
    (folder/'report.json').write_text(json.dumps(report,indent=2));session.close()
print(json.dumps(report))
