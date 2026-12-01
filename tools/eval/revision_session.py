"""Private, expiring owner fixture; pin from native channel before sending its key over HTTPS."""
import hashlib
import json
import ssl
import subprocess
import time
import urllib.request
import urllib.error
import urllib.parse
import uuid
from pathlib import Path
from cdp import Page

ROOT=Path(__file__).resolve().parents[2]

class Session:
    def __init__(self, folder, port=9380):
        self.folder=Path(folder);self.folder.mkdir(parents=True,exist_ok=True)
        self.adb=[str(ROOT/'.tools/android-sdk/platform-tools/adb')]
        devices=[r.split()[0] for r in subprocess.check_output(self.adb+['devices'],text=True).splitlines()[1:] if len(r.split())>=2 and r.split()[1]=='device']
        assert len(devices)==1;self.adb+=['-s',devices[0]]
        self.runs=set();self.toolRuns=set();self.page=Page(self.adb,'nodellm.android',port);self.key=None
        node=self.native('GET','/api/admin/node');self.url=None
        for url in node['urls']:
            parsed=urllib.parse.urlparse(url)
            try:
                pem=ssl.get_server_certificate((parsed.hostname,parsed.port),timeout=4)
                der=ssl.PEM_cert_to_DER_cert(pem)
                assert hashlib.sha256(der).hexdigest()==node['fingerprint'].replace(':','').lower()
                context=ssl.create_default_context(cadata=pem)
                with urllib.request.urlopen(url+'/',context=context,timeout=5) as response:assert response.status==200
                self.url=url;self.context=context;break
            except OSError:continue
        assert self.url,'No pinned HTTPS URL reachable'
        self.user='revision-soak-'+str(uuid.uuid4())
        self.key=self.native('POST','/api/admin/clients',{'userId':self.user,'priority':'LOW','maximumTokens':2048,'dailyTokenLimit':500000,'expiresAt':int(time.time()*1000)+7200000})
        private=self.folder/'fixture-private.json';private.touch(mode=0o600,exist_ok=False)
        private.write_text(json.dumps({**self.key,'url':self.url,'userId':self.user}))
        self.api('PATCH','/api/profile',{'thinkingEffort':'low','historyEnabled':False,'approvalMode':'auto_read'})

    def native(self,method,path,body=None):
        expression="import('/native.js').then(n=>n.request(%s,%s,%s,120000)).then(r=>({status:r.status,data:JSON.parse(r.body||'null')}))"
        result=self.page.evaluate(expression%(json.dumps(method),json.dumps(path),json.dumps('' if body is None else json.dumps(body))))
        assert result['status']<400,(path,result);return result['data']

    def api(self,method,path,body=None):
        data=None if body is None else json.dumps(body).encode()
        request=urllib.request.Request(self.url+path,data=data,method=method,headers={'Content-Type':'application/json','Authorization':'Bearer '+self.key['secret']})
        with urllib.request.urlopen(request,context=self.context,timeout=30) as response:result=json.load(response)
        if method=='POST' and path=='/api/conversations/runs':self.runs.add(result['id'])
        if method=='POST' and path=='/api/tools/runs':self.toolRuns.add(result['id'])
        return result

    def tool(self,name,arguments):
        run=self.api('POST','/api/tools/runs',{'tool':name,'arguments':arguments})
        for _ in range(120):
            if run['state']=='WAITING_APPROVAL':self.native('POST','/api/admin/tool-approvals/'+run['id'],{'allow':True})
            if run['state'] in ['COMPLETED','FAILED','CANCELLED','WAITING_INPUT']:return run
            time.sleep(.2);run=self.api('GET','/api/tools/runs/'+run['id'])
        raise TimeoutError('tool timed out')

    def close(self):
        try:
            if self.key:
                for identifier in self.runs:
                    try:run=self.api('GET','/api/conversations/runs/'+identifier)
                    except urllib.error.HTTPError as error:
                        if error.code==404:continue
                        raise
                    if run['state'] not in ['COMPLETED','FAILED','CANCELLED','INTERRUPTED']:self.api('DELETE','/api/conversations/runs/'+run['id'])
                for identifier in self.toolRuns:
                    try:run=self.api('GET','/api/tools/runs/'+identifier)
                    except urllib.error.HTTPError as error:
                        if error.code==404:continue
                        raise
                    if run['state'] not in ['COMPLETED','FAILED','CANCELLED']:self.api('DELETE','/api/tools/runs/'+identifier)
                self.native('DELETE','/api/admin/clients/'+self.key['id'])
                self.native('POST','/api/admin/clients/'+self.key['id']+'/forget',{})
                digest=hashlib.sha256(self.user.encode()).hexdigest()
                paths=[f'files/{area}/{digest}' for area in ['workspace','conversations','attachments','projects']]
                paths += [f'files/{area}/{digest}{suffix}' for area in ['activity','prompts'] for suffix in ['.json','.json.partial']]
                subprocess.run(self.adb+['shell','run-as','nodellm.android','rm','-rf',*paths],check=True)
                (self.folder/'fixture-private.json').unlink(missing_ok=True)
                (self.folder/'cleanup.json').write_text(json.dumps({'passed':True,'temporaryKeyRevokedAndForgotten':True,'onlyFixtureOwnerDataRemoved':True}))
        finally:self.page.close()
