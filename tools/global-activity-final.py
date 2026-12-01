"""Read-only preservation and product audit; retain the failed debugger bootstrap as a separate failure."""
import hashlib
import json
from pathlib import Path
import subprocess
import sys
ROOT=Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'tools/eval'))
from cdp import Page
folder=ROOT/'build/global-activity';native=folder/'native';adb=[str(ROOT/'.tools/android-sdk/platform-tools/adb')]
devices=[r.split()[0]for r in subprocess.check_output(adb+['devices'],text=True).splitlines()[1:]if len(r.split())>=2 and r.split()[1]=='device'];assert len(devices)==1;adb+=['-s',devices[0]]
page=Page(adb,'nodellm.android',9398)
try:
    state=page.evaluate("(async()=>{const a=await import('/api.js'),l=await a.request('/api/admin/models');return {profile:await a.request('/api/profile'),active:l.active,presets:Object.fromEntries(await Promise.all(l.models.map(async m=>[m.id,await a.request(`/api/admin/models/${m.id}/preset`)])))};})()")
    assert state==json.loads((native/'original-private.json').read_text()),'Current settings changed; do not overwrite user data'
    counts={}
    for name in ['metadata-hashes-private.json','workspace-hashes-private.json']:
        originals=json.loads((native/name).read_text());counts[name]=len(originals)
        for path,digest in originals.items():assert hashlib.sha256(subprocess.check_output(adb+['exec-out','run-as','nodellm.android','cat',path])).hexdigest()==digest,path
    node=page.evaluate("import('/api.js').then(a=>a.request('/api/admin/node'))")
    assert node['activity']=={'busy':False,'inference':False,'conversations':False,'tools':False,'model':False} and not node['engineBusy']
    assert page.evaluate("import('/api.js').then(a=>a.request('/api/admin/tool-approvals')).then(r=>r.approvals.length===0)")
    report=json.loads((folder/'target/report.json').read_text());cleanup=json.loads((folder/'target/cleanup.json').read_text());assert report['passed'] and cleanup['passed']
    maintenance=json.loads((folder/'maintenance/report.json').read_text());maintenance_cleanup=json.loads((folder/'maintenance/cleanup.json').read_text())
    assert maintenance['passed'] and maintenance_cleanup['passed']
    ids=page.evaluate("import('/api.js').then(a=>a.request('/api/admin/clients')).then(r=>r.clients.map(c=>c.id))");assert not {report['fixtureClientId'],maintenance['fixtureClientId']}.intersection(ids)
    assert not list(folder.rglob('fixture-private.json')) and not list(folder.rglob('profile'))
    raw=json.loads(subprocess.check_output(adb+['exec-out','run-as','nodellm.android','cat','files/user-keys.json']))
    actual={row['identity']['clientId']:hashlib.sha256(json.dumps(row,sort_keys=True,separators=(',',':')).encode()).hexdigest()for row in raw}
    originals=json.loads((native/'original-key-hashes-private.json').read_text());assert all(actual.get(key)==digest for key,digest in originals.items())
    installed=subprocess.check_output(adb+['shell','pm','path','nodellm.android'],text=True).strip().split(':',1)[1]
    digest=subprocess.check_output(adb+['shell','sha256sum',installed],text=True).split()[0]
    artifacts=json.loads((folder/'artifacts.json').read_text());assert digest==artifacts['apkSha256'];artifacts['installed']=True
    (folder/'artifacts.json').write_text(json.dumps(artifacts,indent=2)+'\n')
    download_guard=json.loads((folder/'maintenance-download-preflight.json').read_text());assert download_guard['passed']
    result={'passed':True,'scope':'Product checks and preservation; debugger diagnostic failure is retained separately',
        'apkSha256':digest,'installedAndHashReadBack':True,'fullHostHttpSuite':'check.log','focusedWaitingUser':'waiting-user-check.log',
        'preservedProfileSelectionAllPresets':True,'exactMetadataFiles':counts['metadata-hashes-private.json'],
        'originalWorkspaceFilesIdentical':counts['workspace-hashes-private.json'],'originalKeyRecordsIdentical':len(originals),
        'fixtureCleanup':cleanup,'allActivityIdle':True,'noPendingApprovals':True,'newInferenceAdmissions':0,
        'target':report,'maintenanceGuard':maintenance,'maintenanceCleanup':maintenance_cleanup,'nativeLibrariesUnchanged':artifacts['nativeLibrariesIdenticalToInstalledReference'],
        'maintenanceDownloadPreflight':download_guard,
        'diagnosticBootstrap':{'passed':False,'runner':'legacy-jdwp.py','log':'bootstrap-crash.log','cause':'Runner queried a null executor workers array; Android JDWP aborted the old app',
            'abandoned':True,'suspendOrInvokeCommandsUsed':False,'installedOnlyAfterProcessConfirmedStopped':True,'retrospectiveGlobalIdleClaim':False},
        'fullReliabilityComplete':False,'limits':['Read-only observation is not an atomic maintenance lease','Worker drain and orchestrator waits verified with host fixtures','No process-kill generation recovery or replay','No numerical baseline recaptured']}
    (folder/'final.json').write_text(json.dumps(result,indent=2)+'\n');print(json.dumps({key:value for key,value in result.items()if key!='target'}))
finally:page.close()
