"""Capture and independently verify exact current model/preset bytes in a private repo backup."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import subprocess
import tarfile

root=Path(__file__).resolve().parents[1]
parser=argparse.ArgumentParser(description=__doc__);parser.add_argument('--report-dir',type=Path,required=True);args=parser.parse_args()
folder=(root/args.report_dir).resolve();assert folder.is_relative_to(root);folder.mkdir(parents=True,exist_ok=True)
adb=[str(root/'.tools/android-sdk/platform-tools/adb')]
devices=[r.split()[0] for r in subprocess.check_output(adb+['devices'],text=True).splitlines()[1:] if len(r.split())>=2 and r.split()[1]=='device']
assert len(devices)==1;adb+=['-s',devices[0]]
data=subprocess.check_output(adb+['exec-out','run-as','nodellm.android','tar','cf','-','files/model-presets','files/models/library.json'])
p=folder/'preset-metadata-private.tar';p.touch(mode=0o600,exist_ok=False);p.write_bytes(data);hashes={}
with tarfile.open(fileobj=io.BytesIO(data)) as archive:
 for entry in archive:
  if not entry.isfile():continue
  assert entry.name.startswith(('files/model-presets/','files/models/'))
  content=archive.extractfile(entry).read();digest=hashlib.sha256(content).hexdigest()
  assert hashlib.sha256(subprocess.check_output(adb+['exec-out','run-as','nodellm.android','cat',entry.name])).hexdigest()==digest
  hashes[entry.name]=digest
p=folder/'metadata-hashes-private.json';p.touch(mode=0o600,exist_ok=False);p.write_text(json.dumps(hashes,indent=2))
print(json.dumps({'privateMetadataBackupVerified':True,'files':len(hashes)}))
