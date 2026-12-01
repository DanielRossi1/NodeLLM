"""Web coding projects: real reload, owner isolation and private fixture cleanup."""
import base64
import json
from pathlib import Path
import subprocess
import sys
import time
import uuid
from bidi import BrowserProtocol
from cdp import Page


def check(request,execute,session,url,fixture,websocket,folder):
    root=Path(__file__).resolve().parents[2];adb=[str(root/'.tools/android-sdk/platform-tools/adb')]
    devices=[r.split()[0] for r in subprocess.check_output(adb+['devices'],text=True).splitlines()[1:] if len(r.split())>=2 and r.split()[1]=='device'];assert len(devices)==1
    native=Page(adb+['-s',devices[0]],'nodellm.android',9377);peer=None;project=None;protocol=BrowserProtocol(websocket)
    title='Work-LAN-fixture-'+str(uuid.uuid4())
    def js(code,*args):return json.loads(protocol.evaluate('(async function(){return JSON.stringify(await ('+code+'));}).apply(null,'+json.dumps(args)+')'))
    def api(path,body=None,method='POST'):
        return js("import('/api.js').then(a=>a.request(arguments[0],arguments[1]===null?{}:{method:arguments[2],body:JSON.stringify(arguments[1])}))",path,body,method)
    def wait(code,seconds=30):
        end=time.monotonic()+seconds
        while not js(code):assert time.monotonic()<end,code;time.sleep(.1)
    original=api('/api/projects')['projects'];profile_original=api('/api/profile');native_original=native.evaluate("import('/api.js').then(a=>a.request('/api/projects')).then(r=>r.projects)")
    try:
        api('/api/profile',{'historyEnabled':True},'PATCH')
        execute("document.querySelector('#main-nav [data-view=chat]').click();document.querySelector('[data-chat-mode=work]').click()")
        wait("document.body.dataset.workHome==='true'");execute("document.querySelector('#history-toggle').click();document.querySelector('#new-chat').click()")
        execute("document.querySelector('#project-title').value=arguments[0];document.querySelector('#project-form').requestSubmit()",title)
        wait("!!document.querySelector('[data-project-view=files]')");assert not js("!!document.querySelector('#work-new-file')");execute("document.querySelector('[data-project-view=files]').click()");wait("!!document.querySelector('#work-new-file')");project=next(p for p in api('/api/projects')['projects'] if p['title']==title)['id']
        execute("document.querySelector('#work-path').value='src/client.js';document.querySelector('#work-new-file').requestSubmit()");wait("!!document.querySelector('#file-viewer #work-code')")
        execute("const t=document.querySelector('#work-code');t.value='print(17 + 25)';t.dispatchEvent(new Event('input',{bubbles:true}));document.querySelector('#work-save').click()")
        wait("document.querySelector('#work-file-status').textContent==='Saved'")
        before_jobs={j['id'] for j in api('/api/jobs')['jobs']}
        execute("const m=document.querySelector('.file-viewer-menu');m.open=true;[...m.querySelectorAll('button')].find(b=>b.textContent==='Ask AI about this file').click()")
        wait("document.body.dataset.workHome==='false' && document.querySelector('#prompt').value.includes('src/client.js')")
        assert {j['id'] for j in api('/api/jobs')['jobs']}==before_jobs,'Ask AI must only prepare a draft'
        execute("document.querySelector('#prompt').value='Read this JavaScript file and reply only with its printed number: print(17 + 25)';document.querySelector('#prompt').dispatchEvent(new Event('input',{bubbles:true}));document.querySelector('#composer').requestSubmit()")
        wait("document.querySelector('#stop-generation').hidden && !!document.querySelector('.message.assistant,.message.error')",120)
        assert js("!document.querySelector('.message.error') && document.querySelector('.message.assistant').textContent.trim().length>0")
        assert any(c.get('projectId')==project for c in api('/api/chats')['chats'])
        foreign=native.evaluate(f"import('/api.js').then(async a=>{{try{{await a.request('/api/projects/{project}');return 200;}}catch(e){{return e.status;}}}})");assert foreign==404
        peer=native.evaluate("import('/api.js').then(a=>a.request('/api/projects',{method:'POST',body:JSON.stringify({title:'Owner-isolation-fixture'})}))")['id']
        denied=js("import('/api.js').then(async a=>{try{await a.request(arguments[0]);return 200;}catch(e){return e.status;}})",f'/api/projects/{peer}');assert denied==404
        request('POST',f'/session/{session}/url',{'url':url});wait("!!document.querySelector('#composer')")
        js("import('/api.js').then(a=>a.connect(arguments[0]))",fixture['secret'])
        execute("document.querySelector('#main-nav [data-view=chat]').click();document.querySelector('[data-chat-mode=work]').click();document.querySelector('#history-toggle').click()")
        wait(f"!!document.querySelector('[data-project-id=\"{project}\"]')");execute("document.querySelector('[data-project-id=\"'+arguments[0]+'\"]').click()",project)
        wait("!!document.querySelector('[data-project-view=files]')");execute("document.querySelector('[data-project-view=files]').click()");wait("!!document.querySelector('.work-file-list [data-project-path]')");execute("document.querySelector('.work-file-list [data-project-path]').click()")
        wait("document.querySelector('#file-viewer .file-viewer-source')?.textContent==='print(17 + 25)'")
        for width in [320,1200]:
            protocol.call('browsingContext.setViewport',{'context':protocol.context,'viewport':{'width':width,'height':900}})
            assert js("document.documentElement.scrollWidth<=innerWidth&&document.querySelector('#work-panel').scrollWidth<=document.querySelector('#work-panel').clientWidth")
            assert js('innerWidth')==width
            (folder/f'work-client-{width}.png').write_bytes(base64.b64decode(request('GET',f'/session/{session}/screenshot')))
        execute("document.querySelector('[data-chat-mode=chat]').click()");wait("document.body.dataset.workMode==='chat'");execute("document.querySelector('#history-toggle').click()");wait("document.querySelector('#history-status').textContent!=='Loading…'")
        titles=[c['title'] for c in api('/api/chats')['chats'] if c.get('projectId')==project]
        assert js("[...document.querySelectorAll('#history-list .history-entry')].every(b=>!arguments[0].includes(b.textContent))",titles)
        execute("document.querySelector('#history-close').click()")
        return {'passed':True,'normalChatNotMixed':True,'clientWorkspace':True,'filePersistsAfterReload':True,'askAIDraftOnly':True,'realProjectChat':True,'bidirectionalOwner404':True,'actualWidths':[320,1200]}
    finally:
        if protocol:
            protocol.call('browsingContext.setViewport',{'context':protocol.context,'viewport':{'width':1200,'height':900}})
        js("import('/work-ui.js').then(w=>{w.clear();return true;})")
        if project:
            for c in api('/api/chats')['chats']:
                if c.get('projectId')==project:api(f'/api/chats/{c["id"]}/family',{},'DELETE')
            api(f'/api/projects/{project}',{},'DELETE')
        else:
            for p in api('/api/projects')['projects']:
                if p['title']==title:api(f'/api/projects/{p["id"]}',{},'DELETE')
        if peer:native.evaluate(f"import('/api.js').then(a=>a.request('/api/projects/{peer}',{{method:'DELETE'}}))")
        api('/api/profile',{'historyEnabled':profile_original['historyEnabled']},'PATCH');assert api('/api/profile')==profile_original
        assert api('/api/projects')['projects']==original
        assert native.evaluate("import('/api.js').then(a=>a.request('/api/projects')).then(r=>r.projects)")==native_original
        native.close();protocol.close();execute("document.querySelector('#main-nav [data-view=chat]').click()")
