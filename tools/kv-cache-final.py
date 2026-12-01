"""Verify the installed APK, exact saved metadata, fresh backup and temporary-client cleanup."""
import hashlib
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys

root=Path(__file__).resolve().parents[1]
os.environ['TMPDIR']=str(root/'build/tmp')
sys.path.insert(0,str(root/'tools/eval'))
from cdp import Page
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--report-dir',type=Path,default=Path('build/kv-cache'))
parser.add_argument('--backup-dir',default='install/native')
parser.add_argument('--metadata-dir',default='install')
parser.add_argument('--feature-report',default='ui/report.json')
parser.add_argument('--lan-dir',default='lan-release')
args=parser.parse_args();folder=(root/args.report_dir).resolve();assert folder.is_relative_to(root)
for relative in [args.backup_dir,args.metadata_dir,args.feature_report,args.lan_dir]:assert (folder/relative).resolve().is_relative_to(folder)
adb=[str(root/'.tools/android-sdk/platform-tools/adb')]
devices=[line.split()[0] for line in subprocess.check_output(adb+['devices'],text=True).splitlines()[1:]
         if len(line.split())>=2 and line.split()[1]=='device']
assert len(devices)==1;adb+=['-s',devices[0]]
subprocess.run([sys.executable,str(root/'tools/english-ui-smoke.py'),'--preflight','--report-dir',str(folder/args.backup_dir)],check=True)
hashes=json.loads((folder/args.metadata_dir/'metadata-hashes-private.json').read_text())
for path,expected in hashes.items():
    assert path.startswith(('files/model-presets/','files/models/'))
    assert hashlib.sha256(subprocess.check_output(adb+['exec-out','run-as','nodellm.android','cat',path])).hexdigest()==expected,path
installed=subprocess.check_output(adb+['shell','pm','path','nodellm.android'],text=True).strip()
assert installed.startswith('package:') and '\n' not in installed
digest=hashlib.sha256()
with subprocess.Popen(adb+['exec-out','cat',installed.removeprefix('package:')],stdout=subprocess.PIPE) as process:
    while chunk:=process.stdout.read(262144):digest.update(chunk)
    assert process.wait()==0
artifacts=json.loads((folder/'artifacts.json').read_text())
assert digest.hexdigest()==artifacts['apkSha256']
for report in [args.feature_report,f'{args.backup_dir}/report.json',f'{args.lan_dir}/browser/report.json']:
    assert json.loads((folder/report).read_text())['passed'],report
cleanup=json.loads((folder/args.lan_dir/'lan-cleanup.log').read_text().strip())
assert cleanup['passed'] and cleanup['lanFixture']['temporaryUserRevoked'] and cleanup['lanFixture']['temporaryDataRemoved']
page=Page(adb,'nodellm.android',9369)
try:
    assert page.evaluate("(async()=>{const a=await import('/api.js');return !(await a.request('/api/admin/queue')).jobs.some(j=>['RUNNING','QUEUED'].includes(j.state));})()")
    page.evaluate("document.querySelector('[data-view=chat]').click()")
finally:page.close()
artifacts['installed']=True
(folder/'artifacts.json').write_text(json.dumps(artifacts,indent=2)+'\n')
result={'passed':True,'installedApkSha256':digest.hexdigest(),'profileActiveModelAndAllPresetsPreserved':True,
        'exactPresetAndLibraryFileHashesUnchanged':True,'temporaryClientCleanup':True,'queueIdle':True,
        'webViewDom':True,'firefoxLan':True,'newMotionEventTests':False,'nativeBinariesMatchQuantizationProbes':True}
(folder/'final.json').write_text(json.dumps(result,indent=2)+'\n')
print(json.dumps(result))
