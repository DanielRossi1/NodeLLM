"""Read-only lifecycle audit after pre-admission Stop and idle policy/key restart checks."""
import hashlib
import json
from pathlib import Path
import subprocess
import sys

ROOT=Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'tools/eval'))
from cdp import Page
folder=ROOT/'build/lifecycle-stop';adb=[str(ROOT/'.tools/android-sdk/platform-tools/adb')]
devices=[r.split()[0]for r in subprocess.check_output(adb+['devices'],text=True).splitlines()[1:]if len(r.split())>=2 and r.split()[1]=='device'];assert len(devices)==1;adb+=['-s',devices[0]]
page=Page(adb,'nodellm.android',9398)
try:
    state=page.evaluate("(async()=>{const a=await import('/api.js'),l=await a.request('/api/admin/models');return {profile:await a.request('/api/profile'),active:l.active,presets:Object.fromEntries(await Promise.all(l.models.map(async m=>[m.id,await a.request(`/api/admin/models/${m.id}/preset`)])))};})()")
    assert state==json.loads((folder/'native/original-private.json').read_text()),'Current settings changed; do not overwrite user data'
    hashes=json.loads((folder/'native/metadata-hashes-private.json').read_text())
    for name,digest in hashes.items():assert hashlib.sha256(subprocess.check_output(adb+['exec-out','run-as','nodellm.android','cat',name])).hexdigest()==digest
    originals=json.loads((folder/'native/workspace-hashes-private.json').read_text())
    for name,digest in originals.items():assert hashlib.sha256(subprocess.check_output(adb+['exec-out','run-as','nodellm.android','cat',name])).hexdigest()==digest,name
    assert page.evaluate("import('/api.js').then(a=>a.request('/api/admin/node')).then(n=>!n.engineBusy)")
    assert page.evaluate("import('/api.js').then(a=>a.request('/api/admin/tool-approvals')).then(r=>r.approvals.length===0)")
    reports={name:json.loads((folder/name/'report.json').read_text()) for name in ['stop','restart']}
    assert all(report['passed'] for report in reports.values())
    cleanups={name:json.loads((folder/name/'cleanup.json').read_text()) for name in reports}
    assert all(cleanup['passed'] for cleanup in cleanups.values())
    assert not list(folder.rglob('profile'))
    assert not list(folder.rglob('fixture-private.json'))
    client_ids=page.evaluate("import('/api.js').then(a=>a.request('/api/admin/clients')).then(r=>r.clients.map(c=>c.id))")
    fixture_ids=[reports['stop']['fixtureClientId'],*reports['restart']['fixtureClientIds']]
    assert not set(fixture_ids).intersection(client_ids)
    assert not list(folder.rglob('fixture-manifest-private.json'))
    raw_keys=json.loads(subprocess.check_output(adb+['exec-out','run-as','nodellm.android','cat','files/user-keys.json']))
    key_hashes={row['identity']['clientId']:hashlib.sha256(json.dumps(row,sort_keys=True,separators=(',',':')).encode()).hexdigest() for row in raw_keys}
    original_keys=json.loads((folder/'restart/original-key-hashes-private.json').read_text())
    assert all(key_hashes.get(k)==v for k,v in original_keys.items())
    installed=subprocess.check_output(adb+['shell','pm','path','nodellm.android'],text=True).strip().split(':',1)[1]
    digest=subprocess.check_output(adb+['shell','sha256sum',installed],text=True).split()[0]
    artifacts=json.loads((folder/'artifacts.json').read_text());assert digest==artifacts['apkSha256']
    artifacts['installed']=True;(folder/'artifacts.json').write_text(json.dumps(artifacts,indent=2)+'\n')
    result={'passed':True,'apkSha256':digest,'installedAndHashReadBack':True,'focusedJsChecks':'stop-checks.log','hostHttpSuiteRepeated':False,
        'preservedProfileSelectionAllPresets':True,'exactMetadataFiles':len(hashes),'originalWorkspaceFilesIdentical':len(originals),
        'fixtureCleanup':cleanups,'browserProfilesRemoved':True,'engineIdle':True,'noPendingApprovals':True,'nativeLibrariesUnchanged':artifacts['nativeLibrariesIdenticalToInstalledReference'],
        'reports':reports,'originalKeyRecordsIdentical':len(original_keys),'policyPersistenceVerified':True,'newInferenceAdmissions':0,'fullReliabilityComplete':False,'limits':['Jobs remain in memory','Cancellation is cooperative','Existing policy configuration compared without changing master choices','Idle restart only; no generation resume/power-loss proof','No numerical baseline recaptured']}
    (folder/'final.json').write_text(json.dumps(result,indent=2)+'\n')
    print(json.dumps({key:value for key,value in result.items() if key!='reports'}))
finally:page.close()
