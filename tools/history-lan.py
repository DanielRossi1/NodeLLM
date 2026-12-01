"""Firefox LAN: actual JSON download/upload, explicit import review, reload, true viewports and owner isolation."""
import base64
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import sys
import time
import urllib.request
import uuid
ROOT=Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'tools/eval'))
from bidi import BrowserProtocol
from revision_session import Session
from history_fixture import fixture
folder=ROOT/'build/history-transfer/lan';folder.mkdir(parents=True,exist_ok=True)
owner=Session(folder,port=9385);driver=None;session=None;protocol=None;report={'passed':False}
env=os.environ.copy()
for variable,name in [('TMPDIR','tmp'),('XDG_CACHE_HOME','cache'),('XDG_CONFIG_HOME','config'),('XDG_DATA_HOME','data')]:
    path=folder/name;path.mkdir(exist_ok=True);env[variable]=str(path)
profile=folder/'profile';profile.mkdir(exist_ok=True);downloads=folder/'downloads';downloads.mkdir(exist_ok=True)
with socket.socket() as reserve:reserve.bind(('127.0.0.1',0));port=reserve.getsockname()[1]
def request(method,path,body=None):
    query=urllib.request.Request(f'http://127.0.0.1:{port}'+path,data=None if body is None else json.dumps(body).encode(),method=method,headers={'Content-Type':'application/json'})
    with urllib.request.urlopen(query,timeout=60) as response:result=json.load(response)['value']
    if isinstance(result,dict) and 'error' in result:raise RuntimeError(result)
    return result
def execute(script,*args):return request('POST',f'/session/{session}/execute/sync',{'script':script,'args':list(args)})
def js(expression):return json.loads(protocol.evaluate('(async()=>JSON.stringify(await ('+expression+')))()'))
def wait(expression):
    deadline=time.monotonic()+45
    while not js(expression):assert time.monotonic()<deadline,expression;time.sleep(.15)
try:
    owner.api('PATCH','/api/profile',{'historyEnabled':True});owned=fixture(owner.api,'LAN-History-'+str(uuid.uuid4()))
    jobs=owner.api('GET','/api/jobs')['jobs'];log=(folder/'driver.log').open('w')
    driver=subprocess.Popen([str(ROOT/'.tools/geckodriver/geckodriver'),'--host','127.0.0.1','--port',str(port),'--profile-root',str(folder),'--log','fatal'],env=env,stdout=log,stderr=log)
    for _ in range(80):
        try:request('GET','/status');break
        except OSError:time.sleep(.15)
    created=request('POST','/session',{'capabilities':{'alwaysMatch':{'browserName':'firefox','acceptInsecureCerts':True,'webSocketUrl':True,'moz:firefoxOptions':{'args':['-headless','--no-remote','--profile',str(profile)],'prefs':{'browser.download.folderList':2,'browser.download.dir':str(downloads),'browser.download.useDownloadDir':True,'browser.helperApps.neverAsk.saveToDisk':'application/json'}}}}})
    session=created['sessionId'];request('POST',f'/session/{session}/url',{'url':owner.url});protocol=BrowserProtocol(created['capabilities']['webSocketUrl'])
    wait("!!document.querySelector('#composer')")
    js("import('/api.js').then(a=>a.connect("+json.dumps(owner.key['secret'])+"))")
    execute("document.querySelector('[data-view=profile]').click();document.querySelector('[data-preference-section=data]').click()")
    wait("!document.querySelector('#history-export').disabled")
    execute("document.querySelector('#history-export').click()")
    deadline=time.monotonic()+45;files=[]
    while not files:
        files=list(downloads.glob('*.json'));assert time.monotonic()<deadline;time.sleep(.15)
    backup=files[0];data=json.loads(backup.read_text());assert len(data['chats'])==2 and len(data['projects'])==1
    assert data['projects'][0]['files'][0]['content']=='return 55; // 🚀\n'
    js("(()=>{window.__historyImported=null;window.addEventListener('nodellm:history-imported',e=>window.__historyImported=e.detail,{once:true});return true;})()")
    element=request('POST',f'/session/{session}/element',{'using':'css selector','value':'#history-import-file'})
    request('POST',f"/session/{session}/element/{element['element-6066-11e4-a52e-4f735466cecf']}/value",{'text':str(backup)})
    wait("document.querySelector('#history-import-review').open")
    assert len(owner.api('GET','/api/chats')['chats'])==2
    (folder/'review.png').write_bytes(base64.b64decode(request('GET',f'/session/{session}/screenshot')))
    execute("document.querySelector('[data-import-confirm]').click()")
    wait('window.__historyImported!==null');imported=js('window.__historyImported');assert imported['importedChats']==2
    assert len(owner.api('GET','/api/chats')['chats'])==4
    assert owner.api('GET','/api/jobs')['jobs']==jobs,'History transfer must not admit or execute any job'
    for identifier in imported['chatIds']:
        assert owner.page.evaluate("import('/api.js').then(a=>a.request('/api/chats/"+identifier+"').then(()=>200,e=>e.status))")==404
    for width in [320,1200]:
        protocol.call('browsingContext.setViewport',{'context':protocol.context,'viewport':{'width':width,'height':900}})
        for theme in ['light','dark']:
            js(f"import('/theme.js').then(t=>t.setTheme('{theme}')).then(()=>true)")
            assert js('innerWidth')==width and js('document.documentElement.scrollWidth<=innerWidth')
            (folder/f'data-{width}-{theme}.png').write_bytes(base64.b64decode(request('GET',f'/session/{session}/screenshot')))
    request('POST',f'/session/{session}/url',{'url':owner.url});wait("!!document.querySelector('#composer')")
    js("import('/api.js').then(a=>a.connect("+json.dumps(owner.key['secret'])+"))")
    assert js("import('/api.js').then(a=>a.request('/api/chats')).then(r=>r.chats.length)")==4
    assert js("import('/api.js').then(a=>a.request('/api/admin/models').then(()=>200,e=>e.status))")==403
    report.update(passed=True,browserVersion=created['capabilities']['browserVersion'],actualJsonDownload=True,actualFileUploadAndReview=True,roundtripAfterReload=True,workAndVersions=True,owner404=True,admin403=True,noJobAdmission=True,trueViewports=[320,1200],themes=['light','dark'])
finally:
    if protocol:protocol.close()
    if session:
        try:request('DELETE',f'/session/{session}')
        except Exception:pass
    if driver:driver.terminate();driver.wait(timeout=15)
    if profile.exists():shutil.rmtree(profile)
    (folder/'report.json').write_text(json.dumps(report,indent=2));owner.close()
print(json.dumps(report))
