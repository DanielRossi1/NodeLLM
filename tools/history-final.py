"""Read-only final audit: installed bytes, current preserved preferences/metadata and exact fixture cleanup."""
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
ROOT=Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'tools/eval'))
from cdp import Page
folder=ROOT/'build/history-transfer';adb=[str(ROOT/'.tools/android-sdk/platform-tools/adb')]
devices=[r.split()[0] for r in subprocess.check_output(adb+['devices'],text=True).splitlines()[1:] if len(r.split())>=2 and r.split()[1]=='device'];assert len(devices)==1;adb+=['-s',devices[0]]
page=Page(adb,'nodellm.android',9390)
try:
    state=page.evaluate("(async()=>{const a=await import('/api.js'),l=await a.request('/api/admin/models');return {profile:await a.request('/api/profile'),active:l.active,presets:Object.fromEntries(await Promise.all(l.models.map(async m=>[m.id,await a.request(`/api/admin/models/${m.id}/preset`)])))};})()")
    assert state==json.loads((folder/'owner-lock-native/original-private.json').read_text()),'Current saved settings changed; do not overwrite them'
    hashes=json.loads((folder/'owner-lock-native/metadata-hashes-private.json').read_text())
    for name,digest in hashes.items():assert hashlib.sha256(subprocess.check_output(adb+['exec-out','run-as','nodellm.android','cat',name])).hexdigest()==digest
    originals=json.loads((folder/'native/workspace-hashes-private.json').read_text());changed=[]
    for name,digest in originals.items():
        content=subprocess.run(adb+['exec-out','run-as','nodellm.android','cat',name],capture_output=True)
        if content.returncode or hashlib.sha256(content.stdout).hexdigest()!=digest:changed.append(name)
    assert not changed,'Pre-existing workspace bytes changed; inspect without restoring snapshots'
    currentFiles=subprocess.check_output(adb+['shell','run-as','nodellm.android','find','files/workspace','-type','f'],text=True).splitlines()
    assert set(currentFiles)==set(originals),'New files exist: preserve and identify them; never clean up by a broad diff'
    assert not page.evaluate("import('/api.js').then(a=>a.request('/api/admin/queue')).then(r=>r.jobs.some(j=>['RUNNING','QUEUED'].includes(j.state)))")
    clients=page.evaluate("import('/api.js').then(a=>a.request('/api/admin/clients')).then(r=>r.clients)")
    assert not any(c.get('userId','').startswith('revision-soak-') for c in clients),'Temporary owner key still present'
    assert not list(folder.rglob('fixture-private.json')) and not list(folder.rglob('lan-fixture.json'))
    for path in folder.rglob('cleanup.json'):assert json.loads(path.read_text())['passed'],path
    assert not list(folder.rglob('profile')),'Browser profile remains'
    # Check only filenames recorded by our own SAF attempts, never all user documents.
    names=set()
    for path in folder.rglob('picker.xml'):names.update(re.findall(r'nodellm-history-\d{4}-\d{2}-\d{2}-[a-f0-9]{8}\.json',path.read_text()))
    for name in names:assert not subprocess.check_output(adb+['shell','find','/sdcard/Download','-name',name],text=True).strip(),name
    installed=subprocess.check_output(adb+['shell','pm','path','nodellm.android'],text=True).strip().split(':',1)[1]
    digest=subprocess.check_output(adb+['shell','sha256sum',installed],text=True).split()[0]
    artifacts=json.loads((folder/'artifacts.json').read_text());assert digest==artifacts['apkSha256']
    reports={}
    for name in ['target','lan','native-document','capacity','recovery','compatibility']:
        reports[name]=json.loads((folder/name/'report.json').read_text());assert reports[name]['passed'],name
    result={'passed':True,'apkSha256':digest,'installedAndHashReadBack':True,'preservedProfileActiveSelectionAllPresets':True,'exactMetadataFiles':len(hashes),
        'originalWorkspaceFilesIdentical':len(originals),'noFixtureWorkspaceFilesRemain':True,'fixtureCredentialsAndKeysAbsent':True,'browserProfilesRemoved':True,
        'recordedSafDocumentsRemoved':len(names),'queueIdle':True,'hostFullChecks':'check-compatibility.log','focusedNativeChecks':True,'reports':reports,
        'nativeLibrariesUnchanged':artifacts['nativeLibrariesIdenticalToInstalledReference'],'noBundledModels':artifacts['bundledModels']==0,
        'fullProjectComplete':False,'limits':['16 MiB / 4096 records per backup','original attachments excluded; inert notes only','generation jobs remain in memory; no resume or replay after process kill']}
    (folder/'final.json').write_text(json.dumps(result,indent=2)+'\n');artifacts['installed']=True;(folder/'artifacts.json').write_text(json.dumps(artifacts,indent=2)+'\n')
    print(json.dumps({key:value for key,value in result.items() if key!='reports'}))
finally:page.close()
