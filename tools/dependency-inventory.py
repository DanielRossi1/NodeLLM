"""Inventory resolved Android artifacts and exact local license evidence; never infer legal completeness."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import re
from xml.etree import ElementTree as ET
from zipfile import ZipFile
ROOT=Path(__file__).resolve().parents[1]
CACHE=ROOT/'.gradle-home/caches/modules-2/files-2.1'
LEGAL=re.compile(r'^(?:licen[sc]e|notice|copying|copyright)(?:\.(?:txt|md))?$',re.I)
def owned(path):
    resolved=Path(path).resolve();assert resolved.is_relative_to(ROOT),'All paths must remain in this repository';return resolved
def digest(data):return hashlib.sha256(data).hexdigest()
def texts(archive,prefix=''):
    found={}
    for name in archive.namelist():
        if LEGAL.match(Path(name).name):
            assert archive.getinfo(name).file_size<=2**20,'License entry exceeds limit'
            found[prefix+name]=archive.read(name)
    if 'classes.jar' in archive.namelist():
        with ZipFile(io.BytesIO(archive.read('classes.jar'))) as nested:found.update(texts(nested,prefix+'classes.jar!'))
    return found

def pom_licenses(group,name,version,visited=None):
    visited=set() if visited is None else visited
    key=(group,name,version)
    if key in visited or len(visited)>=8:return {'licenses':[],'status':'parent-chain-unresolved'}
    visited.add(key);folder=owned(CACHE/group/name/version);poms=sorted(folder.rglob('*.pom'))
    if len(poms)!=1:return {'licenses':[],'status':'local-pom-unavailable'}
    path=poms[0];root=ET.fromstring(path.read_bytes())
    licenses=[{'name':row.findtext('{*}name'),'url':row.findtext('{*}url')} for row in root.findall('{*}licenses/{*}license')]
    if licenses:return {'licenses':licenses,'status':'declared-in-local-pom','pom':str(path.relative_to(ROOT)),'pomSha256':digest(path.read_bytes())}
    parent=root.find('{*}parent')
    if parent is None:return {'licenses':[],'status':'not-declared-in-local-pom','pom':str(path.relative_to(ROOT))}
    values=[parent.findtext('{*}'+field) for field in ('groupId','artifactId','version')]
    if not all(values) or any('${' in value for value in values):return {'licenses':[],'status':'parent-chain-unresolved'}
    return pom_licenses(*values,visited)

def inventory(artifacts,apk):
    with ZipFile(apk) as package:
        packaged=texts(package)
        for name in package.namelist():
            if name.startswith('assets/') and LEGAL.match(Path(name).stem) and name.endswith('.txt'):packaged[name]=package.read(name)
        # App-owned assets use component names rather than LICENSE filenames.
        for name in package.namelist():
            if name.startswith('assets/licenses/') and name.endswith('.txt') or name=='assets/fonts/bricolage-OFL.txt':packaged[name]=package.read(name)
        native=[{'path':name,'sha256':digest(package.read(name))} for name in package.namelist() if name.endswith('.so')]
    resolved=[]
    for row in artifacts:
        path=owned(row['file']);data=path.read_bytes()
        with ZipFile(path) as archive:legal=texts(archive)
        entry={key:row[key] for key in ('group','name','version','extension')}
        entry.update(file=str(path.relative_to(ROOT)),sha256=digest(data),bytes=len(data),pom=pom_licenses(row['group'],row['name'],row['version']))
        entry['embeddedLegalTexts']=[{'path':name,'sha256':digest(value),'exactTextFoundInApk':any(value in candidate for candidate in packaged.values())} for name,value in legal.items()]
        resolved.append(entry)
    upstream=[]
    for source in ['.tools/llama.cpp/LICENSE','.tools/llama.cpp/licenses/LICENSE-jsonhpp','.tools/quickjs-2026-06-04/LICENSE','.tools/micropython/LICENSE','.tools/katex/LICENSE']:
        path=owned(ROOT/source);value=path.read_bytes()
        upstream.append({'path':source,'sha256':digest(value),'exactTextFoundInApk':any(value in candidate for candidate in packaged.values())})
    return {'inventoryComplete':True,'legalAuditComplete':False,'apk':str(apk.relative_to(ROOT)),'apkSha256':digest(apk.read_bytes()),
        'runtimeArtifacts':resolved,'nativeLibraries':native,'packagedLegalTexts':[{'path':name,'sha256':digest(value),'bytes':len(value)} for name,value in sorted(packaged.items())],
        'upstreamEvidence':upstream,'limitations':['POM declarations are metadata, not full license texts or legal conclusions.','Missing exact-text matches require manual review; headers or merged/modified notices may differ.','Build tools, model weights, source attribution and all transitive bundled source need separate review.']}

def missing_texts(result):
    missing=[row['path'] for row in result['upstreamEvidence'] if not row['exactTextFoundInApk']]
    for artifact in result['runtimeArtifacts']:
        missing.extend(artifact['group']+':'+artifact['name']+':'+artifact['version']+'!'+row['path']
            for row in artifact['embeddedLegalTexts'] if not row['exactTextFoundInApk'])
    return missing

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--artifacts',type=Path,default=ROOT/'build/dependencies/runtime-artifacts.json')
    parser.add_argument('--apk',type=Path,default=ROOT/'build/model-storage/apk/app-debug.apk')
    parser.add_argument('--output',type=Path,default=ROOT/'build/dependencies/inventory.json')
    parser.add_argument('--check-texts',action='store_true',help='Fail if known upstream or embedded artifact legal texts are missing; not a full audit')
    args=parser.parse_args();result=inventory(json.loads(owned(args.artifacts).read_text()),owned(args.apk))
    result['knownTextsCheck']={'passed':not missing_texts(result),'missing':missing_texts(result)}
    output=owned(args.output);output.parent.mkdir(parents=True,exist_ok=True);partial=output.with_suffix('.partial')
    partial.write_text(json.dumps(result,indent=2)+'\n');partial.replace(output)
    print(json.dumps({'runtimeArtifacts':len(result['runtimeArtifacts']),'nativeLibraries':len(result['nativeLibraries']),'packagedLegalTexts':len(result['packagedLegalTexts']),'legalAuditComplete':False,'knownTextsCheck':result['knownTextsCheck']}))
    if args.check_texts and result['knownTextsCheck']['missing']:raise SystemExit(1)
if __name__=='__main__':main()
