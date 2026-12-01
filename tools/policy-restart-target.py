"""Idle restart preserves current master policy and digest-only lifecycle of explicit UUID fixture keys."""
import hashlib
import json
from pathlib import Path
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid
ROOT=Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'tools/eval'))
from cdp import Page
from revision_session import Session
from eval.idle import require_idle
folder=ROOT/'build/lifecycle-stop/restart';folder.mkdir(parents=True,exist_ok=True)
s=Session(folder,port=9397);extra=[];original={};report={'passed':False,'fixtureClientIds':[s.key['id']]}
def private(name,value):
    path=folder/name;path.touch(mode=0o600,exist_ok=False);path.write_text(json.dumps(value,indent=2))
def digest(value):return hashlib.sha256(json.dumps(value,sort_keys=True,separators=(',',':')).encode()).hexdigest()
def raw_keys():return json.loads(subprocess.check_output(s.adb+['exec-out','run-as','nodellm.android','cat','files/user-keys.json']))
def stored_hashes():return {row['identity']['clientId']:digest(row) for row in raw_keys()}
def policy():
    node=s.native('GET','/api/admin/node');return {k:node[k]for k in ['toolRules','endpoints','levels','fingerprint','port'] if k in node}
def probe(secret,path='/api/session'):
    request=urllib.request.Request(s.url+path,headers={'Authorization':'Bearer '+secret})
    try:
        with urllib.request.urlopen(request,context=s.context,timeout=15)as response:return response.status,json.load(response)
    except urllib.error.HTTPError as error:return error.code,json.load(error)
def idle_guard():
    require_idle(s.adb)
    assert not s.native('GET','/api/admin/node')['engineBusy']
    assert not s.native('GET','/api/admin/tool-approvals')['approvals']
    assert all(row['state'] in ['COMPLETED','FAILED','CANCELLED','INTERRUPTED']for row in s.native('GET','/api/conversations/runs')['runs'])
try:
    idle_guard();original={key:value for key,value in stored_hashes().items()if key!=s.key['id']};private('original-key-hashes-private.json',original)
    before_policy=policy();private('policy-private.json',before_policy)
    raw_policy=subprocess.check_output(s.adb+['exec-out','run-as','nodellm.android','cat','shared_prefs/node-config.xml']);policy_hash=hashlib.sha256(raw_policy).hexdigest()
    expires=int(time.time()*1000)+7200000
    s.native('PATCH','/api/admin/clients/'+s.key['id'],{'priority':'HIGH','maximumTokens':17,'dailyTokenLimit':1000,'expiresAt':expires})
    for name,tokens in [('suspended',13),('revoked',23),('expired',7)]:
        key=s.native('POST','/api/admin/clients',{'userId':'restart-'+name+'-'+str(uuid.uuid4()),'priority':'LOW','maximumTokens':tokens,'dailyTokenLimit':999,'expiresAt':int(time.time()*1000)+(1000 if name=='expired' else 7200000)})
        extra.append((name,key));report['fixtureClientIds'].append(key['id'])
        if name=='suspended':s.native('POST','/api/admin/clients/'+key['id']+'/suspend',{})
        if name=='revoked':s.native('DELETE','/api/admin/clients/'+key['id'])
    private('fixture-manifest-private.json',{'active':s.key,'others':extra})
    expected=stored_hashes();ids=set(report['fixtureClientIds']);fixture_hashes={k:v for k,v in expected.items()if k in ids}
    raw=json.dumps(raw_keys());assert all(key['secret'] not in raw for _,key in [('active',s.key),*extra])
    assert all(row['identity']['role']=='USER'for row in raw_keys())
    clients=s.native('GET','/api/admin/clients')['clients'];fixture_settings={row['id']:row['settings']for row in clients if row['id']in ids}
    idle_guard();s.page.close();subprocess.run(s.adb+['shell','am','force-stop','nodellm.android'],check=True)
    subprocess.run(s.adb+['shell','am','start','-n','nodellm.android/.MainActivity'],check=True,capture_output=True)
    end=time.monotonic()+90
    while True:
        pid=subprocess.run(s.adb+['shell','pidof','nodellm.android'],capture_output=True,text=True).stdout.strip()
        sockets=subprocess.check_output(s.adb+['shell','cat','/proc/net/unix'],text=True)
        if pid and '@webview_devtools_remote_'+pid in sockets:
            try:s.page=Page(s.adb,'nodellm.android',9397);s.native('GET','/api/admin/node');break
            except (RuntimeError,StopIteration,OSError,AssertionError):
                s.page.close()
        assert time.monotonic()<end;time.sleep(.25)
    assert policy()==before_policy and hashlib.sha256(subprocess.check_output(s.adb+['exec-out','run-as','nodellm.android','cat','shared_prefs/node-config.xml'])).hexdigest()==policy_hash
    actual=stored_hashes();assert all(actual.get(k)==v for k,v in {**original,**fixture_hashes}.items())
    clients=s.native('GET','/api/admin/clients')['clients'];assert {row['id']:row['settings']for row in clients if row['id']in ids}==fixture_settings
    status,session=probe(s.key['secret']);assert status==200 and session['role']=='USER' and session['maximumTokens']==17
    assert probe(s.key['secret'],'/api/admin/models')[0]==403
    expected_codes={'suspended':'KEY_SUSPENDED','revoked':'KEY_REVOKED','expired':'KEY_EXPIRED'}
    for name,key in extra:
        status,error=probe(key['secret']);assert status==401 and error['code']==expected_codes[name]
        wrong=key['secret'][:-1]+('A'if key['secret'][-1]!='A'else'B');assert probe(wrong)[1]['code']=='UNAUTHORIZED'
    assert not s.native('GET','/api/jobs')['jobs'],'Restart must not replay any request'
    report.update(passed=True,policyEffectiveAndExactBytesPreserved=True,existingKeyRecordsPreserved=len(original),fixtureRecordsExact=True,
        fixtureSettingsExact=True,digestsOnly=True,roleUserOnly=True,lifecycleCodes=expected_codes,activeKeyWorks=True,clientAdmin403=True,
        certificateFingerprintAndPortUnchanged=True,idleRestartNoReplay=True,policyWritesDuringTest=0,
        limits=['Existing persisted master policy compared without changing it','Idle process restart, not power loss or generation recovery'])
finally:
    try:
        for _,key in extra:
            s.native('DELETE','/api/admin/clients/'+key['id']);s.native('POST','/api/admin/clients/'+key['id']+'/forget',{})
        remaining=stored_hashes();assert all(remaining.get(k)==v for k,v in original.items())
        s.close();(folder/'fixture-manifest-private.json').unlink(missing_ok=True)
    finally:(folder/'report.json').write_text(json.dumps(report,indent=2)+'\n')
print(json.dumps(report))
