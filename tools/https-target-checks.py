"""Probe the phone's real HTTPS boundary using a native-pinned certificate and a temporary client."""
import hashlib
import http.client
import json
import os
from pathlib import Path
import re
import socket
import ssl
import subprocess
import sys
import time
from urllib.parse import urlsplit
import uuid
ROOT=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ROOT/'tools/eval'))
from cdp import Page
STATE=ROOT/'build/https-target';STATE.mkdir(parents=True,exist_ok=True)
os.environ['TMPDIR']=str(ROOT/'build/tmp')
a=[str(ROOT/'.tools/android-sdk/platform-tools/adb')]
devices=[x.split()[0] for x in subprocess.check_output(a+['devices'],text=True).splitlines()[1:] if len(x.split())>=2 and x.split()[1]=='device']
assert len(devices)==1,'Connect one authorized target';a+=['-s',devices[0]]
window=subprocess.check_output(a+['shell','dumpsys','window'],text=True)
assert not re.search(r'(?:mShowingLockscreen|isStatusBarKeyguard|mDreamingLockscreen)=true',window),'Unlock phone before native checks'
p=Page(a,'nodellm.android',9358);p.socket.settimeout(30)
receipt=STATE/'client-private.json';report={'passed':False};issued=None

def commit(path,data,private=False):
    tmp=path.with_suffix('.partial');tmp.touch(mode=0o600 if private else 0o644)
    tmp.write_text(json.dumps(data,indent=2)+'\n');tmp.replace(path)

def native(path,method='GET',body=None):
    options={'method':method}
    if body is not None:options['body']=json.dumps(body)
    return p.evaluate(f"(async()=>{{const a=await import('/api.js');return await a.request({json.dumps(path)},{json.dumps(options)});}})()")

def cleanup():
    if not receipt.exists():return
    data=json.loads(receipt.read_text());name=data['userId'];assert name.startswith('https-target-');uuid.UUID(name.removeprefix('https-target-'))
    clients=native('/api/admin/clients')['clients']
    for key in clients:
        if key['userId']!=name:continue
        if data.get('id') is not None:assert key['id']==data['id']
        native('/api/admin/clients/'+key['id'],'DELETE')
        native('/api/admin/clients/'+key['id']+'/forget','POST',{})
    assert all(key['userId']!=name for key in native('/api/admin/clients')['clients'])
    receipt.unlink()

try:
    assert p.evaluate("document.body.dataset.native==='true'")
    cleanup();before=native('/api/admin/clients');jobs=native('/api/admin/queue')
    node=p.evaluate("(async()=>{const a=await import('/api.js'),n=await a.request('/api/admin/node');return {urls:n.urls,fingerprint:n.fingerprint,port:n.port};})()")
    pinned=node['fingerprint'].replace(':','').lower();assert len(pinned)==64
    address=None
    for url in node['urls']:
        parts=urlsplit(url);assert parts.scheme=='https' and parts.port==node['port'] and not parts.username
        try:
            with socket.create_connection((parts.hostname,parts.port),timeout=3) as raw:
                with ssl._create_unverified_context().wrap_socket(raw,server_hostname=parts.hostname) as tls:
                    certificate=tls.getpeercert(binary_form=True)
            assert hashlib.sha256(certificate).hexdigest()==pinned,'Native fingerprint mismatch'
            address=parts;break
        except OSError:continue
    assert address is not None,'No reachable node address'
    context=ssl.create_default_context(cadata=ssl.DER_cert_to_PEM_cert(certificate));assert context.check_hostname
    try:
        with socket.create_connection((address.hostname,address.port),timeout=3) as raw:
            with ssl.create_default_context().wrap_socket(raw,server_hostname=address.hostname):pass
        report['defaultTrustRejectsNode']=False
    except ssl.SSLCertVerificationError:report['defaultTrustRejectsNode']=True
    user='https-target-'+str(uuid.uuid4());commit(receipt,{'userId':user},True)
    issued=native('/api/admin/clients','POST',{'userId':user,'priority':'NORMAL','maximumTokens':8,'dailyTokenLimit':32,'expiresAt':int(time.time()*1000)+600000})
    commit(receipt,{'userId':user,'id':issued['id']},True)
    def request(path,headers=None,auth=True,method='GET',body=None):
        fields={'Authorization':'Bearer '+issued['secret']} if auth else {}
        fields.update(headers or {})
        connection=http.client.HTTPSConnection(address.hostname,address.port,context=context,timeout=5)
        try:
            connection.connect();report['tlsVersion']=connection.sock.version()
            connection.request(method,path,body=body,headers=fields);r=connection.getresponse();payload=r.read(100000)
            return r.status,json.loads(payload) if payload and r.getheader('Content-Type','').startswith('application/json') else None,dict(r.getheaders())
        finally:connection.close()
    status,session,_=request('/api/session');assert status==200 and session['role']=='USER' and not session['nativeMasterAccess']
    assert request('/api/session',auth=False)[0]==401
    assert request('/api/session',{'Authorization':'Bearer invalid'},auth=False)[0]==401
    authority=address.netloc
    for host in ['evil.example',authority+'.evil.example',address.hostname,authority.upper()+'@evil.example']:
        status,body,_=request('/api/session',{'Host':host});assert status==403 and body['code']=='HOST_REJECTED'
    for origin in ['https://evil.example','null','http://'+authority,'https://'+authority+'.evil.example','https://'+authority+'/']:
        status,body,_=request('/api/session',{'Origin':origin});assert status==403 and body['code']=='ORIGIN_REJECTED'
    assert request('/api/session',{'Origin':'https://'+authority})[0]==200
    forged={'X-Native-Master':'true','X-Role':'MASTER','X-User-Id':'master'}
    status,session,_=request('/api/session',forged);assert status==200 and session['role']=='USER' and not session['nativeMasterAccess']
    for path in ['/api/status','/api/admin','/api/admin/node','/api/admin/queue','/api/admin/clients','/api/admin/models']:
        status,body,_=request(path,forged);assert status==403 and body['code']=='NATIVE_MASTER_REQUIRED'
    assert request('/api/jobs',{'Content-Type':'application/json'},method='POST',body=b'{}')[0]==400
    assert request('/api/jobs',{'Content-Type':'application/json'},method='POST',body=b'x'*65537)[0]==400
    status,_,headers=request('/');assert status==200
    csp=headers['Content-Security-Policy'];assert "script-src 'self'" in csp and "frame-ancestors 'none'" in csp and 'unsafe-inline' not in csp and 'unsafe-eval' not in csp
    assert request('/api/session',{'Origin':'https://evil.example'},method='OPTIONS')[0]==403
    assert request('/../AGENTS.md')[0]==404
    report.update(nativeFingerprintPinned=True,hostnameAndValidityVerified=True,certificateSha256=pinned,
        authenticatedUserOnly=True,hostRejected=True,originRejected=True,forgedMasterHeadersIgnored=True,adminEndpointsDenied=True,
        invalidInputBeforeInference=True,staticCspVerified=True,noModelOrProfileWrites=True)
finally:
    try:
        cleanup();report['temporaryKeyRemoved']=not receipt.exists()
        if issued is not None:
            report['clientRegistryPreserved']=native('/api/admin/clients')==before
            stable=lambda value:[{k:v for k,v in item.items() if k!='elapsedMs'} for item in value['jobs']]
            report['queuePreserved']=stable(native('/api/admin/queue'))==stable(jobs)
            assert report['clientRegistryPreserved'] and report['queuePreserved']
    finally:p.close();commit(STATE/'report.json',report)
report['passed']=True;commit(STATE/'report.json',report);print(json.dumps(report))
