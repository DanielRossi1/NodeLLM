"""Verify current installed revision and exact preserved model metadata; no fixture-wide cleanup."""
import hashlib
import json
from pathlib import Path
import subprocess
import sys
ROOT=Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'tools/eval'))
from cdp import Page
folder=ROOT/'build/revision-16';postfix=folder/'postfix';adb=[str(ROOT/'.tools/android-sdk/platform-tools/adb')]
devices=[r.split()[0] for r in subprocess.check_output(adb+['devices'],text=True).splitlines()[1:] if len(r.split())>=2 and r.split()[1]=='device']
assert len(devices)==1;adb+=['-s',devices[0]]
subprocess.run([sys.executable,str(ROOT/'tools/english-ui-smoke.py'),'--preflight','--report-dir',str(folder/'native')],check=True)
hashes=json.loads((folder/'native/metadata-hashes-private.json').read_text())
for path,expected in hashes.items():
    assert path.startswith(('files/model-presets/','files/models/'))
    assert hashlib.sha256(subprocess.check_output(adb+['exec-out','run-as','nodellm.android','cat',path])).hexdigest()==expected,path
installed=subprocess.check_output(adb+['shell','pm','path','nodellm.android'],text=True).strip()
assert installed.startswith('package:') and '\n' not in installed
digest=hashlib.sha256()
with subprocess.Popen(adb+['exec-out','cat',installed.removeprefix('package:')],stdout=subprocess.PIPE) as process:
    while chunk:=process.stdout.read(262144):digest.update(chunk)
    assert process.wait()==0
artifacts=json.loads((postfix/'artifacts.json').read_text());assert digest.hexdigest()==artifacts['apkSha256']
reports={}
for relative in ['native/report.json','storage-target.json','ui/report.json','work-ui-repeat/report.json',
                 'skills-ui/report.json','postfix/target-question/report.json','postfix/lan/browser/report.json']:
    reports[relative]=json.loads((folder/relative).read_text());assert reports[relative]['passed'],relative
reader=json.loads((postfix/'target-repeat/report.json').read_text())
assert reader['documentPages']>1 and reader['projectPages']>1 and all(reader[key] for key in ['webOptionalOffsetAndPaging','relaxedArrayNativeDialog','modelDocument'])
assert json.loads((postfix/'target-arguments/report.json').read_text())['readApprovedWriteSavedVersion2AndExecuted55']
for relative in ['soak-45min/cleanup.json','postfix/target/cleanup.json','postfix/target-repeat/cleanup.json','postfix/target-protocol/cleanup.json','postfix/target-arguments/cleanup.json','postfix/target-question/cleanup.json']:
    assert json.loads((folder/relative).read_text())['passed'],relative
cleanup=json.loads((postfix/'lan/lan-cleanup.log').read_text().strip())
assert cleanup['passed'] and cleanup['lanFixture']['temporaryUserRevoked'] and cleanup['lanFixture']['temporaryDataRemoved']
soak=json.loads((folder/'soak-45min/analysis.json').read_text());assert soak['fixtureCleanup'] and soak['durationMinutes']>=45
assert not list(folder.rglob('fixture-private.json')) and not list(folder.rglob('lan-fixture.json')),'Temporary credentials remain'
owned_clients=set()
for directory in [folder/'soak-45min',*postfix.glob('target-*')]:
    for path in directory.glob('*.json'):
        data=json.loads(path.read_text());result=data.get('result',{}) if isinstance(data,dict) else {}
        if isinstance(result,dict) and result.get('userId','').startswith('revision-soak-'):owned_clients.add(result['clientId'])
page=Page(adb,'nodellm.android',9391)
try:
    assert page.evaluate("import('/api.js').then(async a=>!(await a.request('/api/admin/queue')).jobs.some(j=>['RUNNING','QUEUED'].includes(j.state)))")
    remaining=page.evaluate("import('/api.js').then(a=>a.request('/api/admin/clients')).then(r=>r.clients.map(c=>c.id))")
    assert not owned_clients.intersection(remaining),'A recorded temporary client remains'
    page.evaluate("document.querySelector('[data-view=chat]').click()")
finally:page.close()
artifacts['installed']=True;(postfix/'artifacts.json').write_text(json.dumps(artifacts,indent=2)+'\n')
result={'passed':True,'installedApkSha256':digest.hexdigest(),'profileActiveModelAndAllPresetsPreserved':True,
        'exactPresetAndLibraryFileHashesUnchanged':True,'temporaryClientCleanup':True,'queueIdle':True,
        'checks':list(reports),'soakMinutes':soak['durationMinutes'],'soakRuns':soak['totalRuns'],
        'recordedTemporaryClientIdsAbsent':len(owned_clients),'temporaryCredentialFilesAbsent':True,
        'newMotionEventTests':False,'nativeLibrariesMatchActualPreRevisionApk':artifacts['nativeLibrariesIdenticalToInstalledReference'],
        'numericalBaselinesRecaptured':False,'fullLegalAudit':False}
(postfix/'final.json').write_text(json.dumps(result,indent=2)+'\n');print(json.dumps(result))
