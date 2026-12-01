"""Idle-only process restart: completed import survives; only UUID staged records are recovered away."""
import hashlib
import json
import shlex
from pathlib import Path
import subprocess
import sys
import time
import uuid
ROOT=Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'tools/eval'))
from cdp import Page
from eval.idle import require_idle
from revision_session import Session
from history_fixture import fixture,export,restore
folder=ROOT/'build/history-transfer/recovery';folder.mkdir(parents=True,exist_ok=True)
session=Session(folder,port=9387);report={'passed':False}
def raw(name,data):
    path=f'files/workspace/{hashlib.sha256(session.user.encode()).hexdigest()}/{name}.json'
    assert all(part not in ['.','..'] for part in path.split('/'))
    subprocess.run(session.adb+['shell','run-as','nodellm.android','sh','-c',shlex.quote('cat > '+path)],input=json.dumps(data).encode(),check=True)
try:
    assert not any(j['state'] in ['RUNNING','QUEUED'] for j in session.native('GET','/api/admin/queue')['jobs'])
    session.api('PATCH','/api/profile',{'historyEnabled':True})
    original=fixture(session.api,'Recovery-'+str(uuid.uuid4()));text=export(session.api,original['chatId']);completed=restore(session.api,text)
    stagedChat=session.api('POST','/api/chats/archive',{'title':'Uncommitted UUID fixture'})
    stagedProject=session.api('POST','/api/projects',{'title':'Uncommitted UUID fixture'})
    session.api('POST',f"/api/projects/{stagedProject['id']}/files/write",{'path':'new.js','content':'return 1;','expectedVersion':0})
    journal='import.'+str(uuid.uuid4());raw(journal,{'phase':'staged','chats':[stagedChat['id']],'projects':[stagedProject['id']]})
    committedJournal='import.'+str(uuid.uuid4());raw(committedJournal,{'phase':'committed','chats':completed['chatIds'],'projects':completed['projectIds']})
    # These fixture IDs are exactly the pending records of an interrupted commit; no existing owner data is edited.
    assert not any(j['state'] in ['RUNNING','QUEUED'] for j in session.native('GET','/api/admin/queue')['jobs'])
    assert not session.native('GET','/api/admin/tool-approvals')['approvals'],'User approval is pending; do not restart'
    require_idle(session.adb)
    session.page.close();subprocess.run(session.adb+['shell','am','force-stop','nodellm.android'],check=True)
    subprocess.run(session.adb+['shell','am','start','-n','nodellm.android/.MainActivity'],check=True,capture_output=True)
    for _ in range(120):
        pid=subprocess.run(session.adb+['shell','pidof','nodellm.android'],capture_output=True,text=True).stdout.strip()
        sockets=subprocess.check_output(session.adb+['shell','cat','/proc/net/unix'],text=True)
        if pid and '@webview_devtools_remote_'+pid in sockets:time.sleep(1);break
        time.sleep(.25)
    else:raise RuntimeError('WebView did not return')
    session.page=Page(session.adb,'nodellm.android',9387)
    deadline=time.monotonic()+90
    while not session.native('GET','/api/capabilities')['runtimeReady']:
        assert time.monotonic()<deadline;time.sleep(.5)
    rows=session.api('GET','/api/chats')['chats'];ids={r['id'] for r in rows}
    assert stagedChat['id'] not in ids and set(original['chatIds']+completed['chatIds'])<=ids
    projects=session.api('GET','/api/projects')['projects'];project_ids={r['id'] for r in projects}
    assert stagedProject['id'] not in project_ids and set(original['projectIds']+completed['projectIds'])<=project_ids
    assert json.loads(export(session.api,completed['chatIds'][0]))['projects'][0]['files'][0]['content']=='return 55; // 🚀\n'
    base=f"files/workspace/{hashlib.sha256(session.user.encode()).hexdigest()}"
    files=subprocess.check_output(session.adb+['shell','run-as','nodellm.android','ls',base],text=True).splitlines()
    assert not any(stagedChat['id'] in n or stagedProject['id'] in n or n.startswith('import.') for n in files)
    assert not session.api('GET','/api/jobs')['jobs'],'No saved request was replayed'
    report.update(passed=True,idleBeforeRestart=True,completedImportSurvived=True,stagedImportRecoveredBeforeListing=True,onlyPendingIdsRemoved=True,committedJournalRetainedData=True,physicalPendingFilesRemoved=True,noJobReplay=True)
finally:
    (folder/'report.json').write_text(json.dumps(report,indent=2));session.close()
print(json.dumps(report))
