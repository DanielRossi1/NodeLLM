"""Audit packaged assets, empty model payload, matching native libraries and Android release checks."""
import hashlib
import argparse
import json
from pathlib import Path
import shutil
import struct
import subprocess
import xml.etree.ElementTree as ET
import zipfile

root=Path(__file__).resolve().parents[1]
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--report-dir',type=Path,required=True)
parser.add_argument('--native-reference',type=Path,required=True)
args=parser.parse_args();folder=(root/args.report_dir).resolve();assert folder.is_relative_to(root)
folder.mkdir(parents=True,exist_ok=True);destination=folder/'apk';destination.mkdir(exist_ok=True)
for kind,name in [('debug','app-debug.apk'),('androidTest/debug','app-debug-androidTest.apk')]:
    shutil.copy2(root/f'android/app/build/outputs/apk/{kind}/{name}',destination/name)
apk=destination/'app-debug.apk'
with zipfile.ZipFile(apk) as current,zipfile.ZipFile(root/'build/legal-packaging/apk/app-debug.apk') as old,\
        zipfile.ZipFile(root/args.native_reference) as tested:
    libraries=[name for name in current.namelist() if name.endswith('.so')]
    assert len(libraries)==14
    assert all(current.read(name)==tested.read(name) for name in libraries)
    for name in libraries:
        data=current.read(name);offset=struct.unpack_from('<Q',data,32)[0];size,count=struct.unpack_from('<HH',data,54)
        for index in range(count):
            kind,flags,file_offset,address,physical,file_size,memory_size,alignment=struct.unpack_from('<IIQQQQQQ',data,offset+index*size)
            if kind==1:assert alignment>=16384 and address%16384==file_offset%16384,name
    assets=[file for file in (root/'web').rglob('*') if file.is_file()]
    for file in assets:assert current.read('assets/'+file.relative_to(root/'web').as_posix())==file.read_bytes(),file
    skills=[file for file in (root/'node-skills').rglob('*') if file.is_file()]
    for file in skills:assert current.read('assets/'+file.relative_to(root/'node-skills').as_posix())==file.read_bytes(),file
    bundled=[name for name in current.namelist() if name.lower().endswith(('.gguf','.ggml','.safetensors','.onnx','.pt','.pth'))]
    assert not bundled,bundled
    for name in current.namelist():
        if name.startswith('assets/') and current.getinfo(name).file_size>4:assert current.read(name)[:4]!=b'GGUF',name
    changed=[name for name in libraries if current.read(name)!=old.read(name)]
lint={severity:sum(item.attrib.get('severity')==severity for item in ET.parse(root/'android/app/build/reports/lint-results-debug.xml').getroot())for severity in ['Error','Warning']}
assert lint['Error']==0
build_tools=root/'.tools/android-sdk/build-tools/35.0.0'
for name,log in [('app-debug.apk','signature-final.log'),('app-debug-androidTest.apk','signature-test-final.log')]:
    with (folder/log).open('w') as output:
        subprocess.run([str(build_tools/'apksigner'),'verify','--verbose',str(destination/name)],check=True,stdout=output)
with (folder/'zipalign-final.log').open('w') as output:
    subprocess.run([str(build_tools/'zipalign'),'-c','-P','16','-v','4',str(apk)],check=True,stdout=output)
subprocess.run(['python3',str(root/'tools/dependency-inventory.py'),'--check-texts','--apk',str(apk),'--output',str(folder/'inventory.json')],check=True)
result={'passed':True,'apkSha256':hashlib.sha256(apk.read_bytes()).hexdigest(),
        'testApkSha256':hashlib.sha256((destination/'app-debug-androidTest.apk').read_bytes()).hexdigest(),
        'matchingWebAssets':len(assets),'nativeLibraries':len(libraries),'changedNativeLibrariesVersus3f':changed,
        'nativeLibrariesIdenticalToInstalledReference':True,'bundledModels':0,'matchingSkillAssets':len(skills),'nativeReference':str(args.native_reference),'elfLoadSegments16KiB':True,'lint':lint,'installed':False}
(folder/'artifacts.json').write_text(json.dumps(result,indent=2)+'\n')
print(json.dumps(result))
