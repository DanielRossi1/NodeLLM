"""Actual WebView UI and HTTPS feature checks, preserving the master's profile and theme."""
import base64
import json
import sys
import time
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'tools/eval'))
from revision_session import Session
folder=ROOT/'build/revision-16/ui';session=Session(folder,9382);page=session.page;report={'passed':False,'questions':[]}
original=page.evaluate("({theme:document.documentElement.dataset.theme||'system',stored:localStorage.getItem('nodellm-theme')})")
def command(method,params):
    page.sequence+=1;sequence=page.sequence;page._send({'id':sequence,'method':method,'params':params})
    while True:
        response=page._receive()
        if response.get('id')==sequence:
            assert 'error' not in response,response;return response.get('result',{})
def capture(name):
    (folder/(name+'.png')).write_bytes(base64.b64decode(command('Page.captureScreenshot',{'format':'png','captureBeyondViewport':False})['data']))
def wait(expression):
    end=time.monotonic()+60
    while not page.evaluate(expression):
        assert time.monotonic()<end,expression;time.sleep(.2)
try:
    profile=session.api('GET','/api/profile');fields={'occupation':'Test engineer','expertise':'Embedded systems','interests':'Reliable local AI','responseStyle':'Concise and precise'}
    session.api('PATCH','/api/profile',fields);assert all(session.api('GET','/api/profile')[k]==v for k,v in fields.items())
    master=session.native('GET','/api/profile');assert all(master.get(k)!=v for k,v in fields.items());report['profileOwnerIsolationAndPersistence']=True
    tools=session.api('GET','/api/tools')['tools'];assert next(t for t in tools if t['id']=='web.search')['ready']
    search=session.tool('web.search',{'query':'Android ActivityManager MemoryInfo availMem developer.android.com'})
    report['keylessSearch']=search;assert search['state']=='COMPLETED',search
    fetched=session.tool('web.fetch',{'url':'https://developer.android.com/reference/android/app/ActivityManager.MemoryInfo'})
    report['publicPage']=fetched;assert fetched['state']=='COMPLETED' and 'availMem' in fetched['result']['output'],fetched
    skills=session.tool('skills.read',{'name':'web'})
    report['webSkill']=skills['state'];assert skills['state']=='COMPLETED',skills
    library=session.native('GET','/api/admin/models');assert library['memory'][library['active']]['fit']=='LOADED';report['loadedModelFit']='LOADED'
    for width in [320,390,1024]:
        command('Emulation.setDeviceMetricsOverride',{'width':width,'height':900,'deviceScaleFactor':1,'mobile':width<650})
        for theme in ['light','dark']:
            page.evaluate(f"import('/theme.js').then(t=>t.setTheme('{theme}'))")
            for view in ['chat','models','admin','profile','node']:
                page.evaluate(f"document.querySelector('#main-nav [data-view={view}]').click()")
                if view=='profile':
                    page.evaluate("document.querySelector('[data-preference-section=personalization]').click()")
                    wait("!!document.querySelector('#user-occupation')")
                time.sleep(.25)
                assert page.evaluate('document.documentElement.scrollWidth<=innerWidth'),(view,width,theme)
                assert page.evaluate("(()=>{const t=document.querySelector('#theme').getBoundingClientRect();return t.width>=40&&t.height>=40&&t.right<=innerWidth;})()")
                capture(f'{view}-{width}-{theme}')
            run=session.native('POST','/api/tools/runs',{'tool':'user.ask','arguments':{'question':'Which output would you prefer?','choices':json.dumps(['Short explanation','Detailed example','Runnable code'])}})
            report['questions'].append(run['id'])
            assert run['state']=='WAITING_INPUT'
            page.evaluate(f"(async()=>{{const a=await import('/api.js'),q=await import('/user-question.js');window.__revisionQuestion=q.controller(a.sessionClient(),()=>true);await window.__revisionQuestion.open({json.dumps(run['id'])});}})()")
            assert page.evaluate("document.querySelectorAll('.user-question input[type=radio]').length===3 && !!document.querySelector('.user-question textarea')")
            assert page.evaluate("(()=>{const d=document.querySelector('.user-question').getBoundingClientRect();return d.left>=0&&d.right<=innerWidth&&d.height<=innerHeight;})()")
            capture(f'question-{width}-{theme}')
            page.evaluate("(()=>{const t=document.querySelector('#user-question-free');t.value='My own fixture answer';t.dispatchEvent(new Event('input'));document.querySelector('.user-question form').requestSubmit();})()")
            wait("!document.querySelector('.user-question')");assert session.native('GET','/api/tools/runs/'+run['id'])['result']['output']=='My own fixture answer'
            page.evaluate('window.__revisionQuestion.dispose();delete window.__revisionQuestion')
    page.evaluate("document.querySelector('#theme').click()");saved=page.evaluate("localStorage.getItem('nodellm-theme')");assert saved in ['light','dark']
    page.evaluate('location.reload()');wait("!!document.querySelector('#main-nav [data-view=profile]') && document.body.dataset.native==='true'")
    assert page.evaluate('document.documentElement.dataset.theme')==saved;report['themeReload']=True
    icon=page.evaluate("(async()=>{const i=new Image();i.src='/mark.svg';await i.decode();const c=document.createElement('canvas');c.width=c.height=432;c.getContext('2d').drawImage(i,0,0,432,432);return c.toDataURL('image/png').split(',')[1];})()")
    (folder/'app-icon.png').write_bytes(base64.b64decode(icon))
    report.update(passed=True,widths=[320,390,1024],themes=['light','dark'],questionThreeChoicesAndFreeText=True,themeToggleReachable=True,englishPersonalization=True)
finally:
    try:
        for identifier in report['questions']:session.native('DELETE','/api/tools/runs/'+identifier)
        command('Emulation.clearDeviceMetricsOverride',{})
        page.evaluate(f"(async()=>{{const t=await import('/theme.js');t.setTheme({json.dumps(original['theme'])});const v={json.dumps(original['stored'])};if(v===null)localStorage.removeItem('nodellm-theme');else localStorage.setItem('nodellm-theme',v);window.__revisionQuestion?.dispose();delete window.__revisionQuestion;}})()")
        report['themeRestored']=page.evaluate("({theme:document.documentElement.dataset.theme||'system',stored:localStorage.getItem('nodellm-theme')})")==original
    finally:session.close();(folder/'report.json').write_text(json.dumps(report,indent=2))
print(json.dumps({k:v for k,v in report.items() if k not in ['keylessSearch','publicPage']}))
