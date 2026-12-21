"""Revision UI in a real authenticated Firefox page, using only its temporary owner's data."""
import base64
import json
import time
from bidi import BrowserProtocol

def check(request,execute,session,websocket,folder,fixture):
    protocol=BrowserProtocol(websocket)
    def js(code,*args):return json.loads(protocol.evaluate('(async function(){return JSON.stringify(await ('+code+'));}).apply(null,'+json.dumps(args)+')'))
    def api(path,body=None,method='GET'):
        return js("import('/api.js').then(a=>a.request(arguments[0],arguments[1]===null?{}:{method:arguments[2],body:JSON.stringify(arguments[1])}))",path,body,method)
    def wait(code,seconds=30):
        deadline=time.monotonic()+seconds
        while not js(code):assert time.monotonic()<deadline,code;time.sleep(.1)
    original=api('/api/profile');theme=execute("return localStorage.getItem('nodellm-theme')")
    report={}
    try:
        execute("document.querySelector('#main-nav [data-view=profile]').click();document.querySelector('[data-preference-section=personalization]').click()")
        wait("document.querySelector('#display-name').value.length>0")
        fields={'user-occupation':'Research engineer','user-expertise':'Embedded deployment','user-interests':'Reliable models','user-response-style':'Use practical examples'}
        execute("for(const [id,value] of Object.entries(arguments[0])){const e=document.getElementById(id);e.value=value;e.dispatchEvent(new Event('input',{bubbles:true}));}document.querySelector('#personalization-form').requestSubmit()",fields)
        wait("document.querySelector('#preferences-status').textContent==='Preferences saved.'")
        assert api('/api/profile')['occupation']=='Research engineer'
        execute("document.querySelector('[data-preference-section=general]').click();document.querySelector('[data-theme-choice=dark]').click()")
        saved=execute("return localStorage.getItem('nodellm-theme')");assert saved=='dark'
        execute('window.__revisionBeforeReload=true;location.reload()')
        wait("!window.__revisionBeforeReload && document.readyState==='complete' && !!document.querySelector('#main-nav [data-view=profile]')")
        execute("document.querySelector('#main-nav [data-view=profile]').click();document.querySelector('[data-preference-section=account]').click();document.querySelector('#profile-access').click()")
        wait("document.querySelector('#login-dialog').open")
        execute("document.querySelector('#api-key').value=arguments[0];document.querySelector('#login-form').requestSubmit()",fixture['secret'])
        wait("!document.querySelector('#login-dialog').open && document.querySelector('#profile-name')?.textContent==='Client di prova'")
        execute("document.querySelector('#main-nav [data-view=profile]').click();document.querySelector('[data-preference-section=personalization]').click()")
        wait("document.querySelector('#user-occupation')?.value==='Research engineer'")
        assert execute('return document.documentElement.dataset.theme')==saved
        report['profileAndThemeReload']=True
        execute("document.querySelector('#main-nav [data-view=chat]').click();document.querySelector('#composer-plus').click()")
        wait("!document.querySelector('[data-tool=\"web.search\"]').disabled")
        assert execute("return document.querySelector('[data-tool=\"web.search\"] small').textContent")!='Setup required'
        execute("document.querySelector('#composer-plus').click()")
        run=api('/api/tools/runs',{'tool':'user.ask','arguments':{'question':'Choose the output style','choices':"['Concise','Detailed','Code']"}},'POST')
        assert run['state']=='WAITING_INPUT'
        js("import('/api.js').then(async a=>{const q=await import('/user-question.js');window.__revisionQuestion=q.controller(a.sessionClient(),()=>true);await window.__revisionQuestion.open(arguments[0]);return true;})",run['id'])
        assert execute("return document.querySelectorAll('.user-question input[type=radio]').length")==3
        (folder/'question-client.png').write_bytes(base64.b64decode(request('GET',f'/session/{session}/screenshot')))
        execute("document.querySelectorAll('.user-question input')[1].click();document.querySelector('.user-question form').requestSubmit()")
        wait("!document.querySelector('.user-question')")
        assert api('/api/tools/runs/'+run['id'])['result']['output']=='Detailed'
        report['questionChoiceAndExplicitAnswer']=True
        execute("window.__revisionQuestion.dispose();delete window.__revisionQuestion")
        api('/api/profile',{key:original[key] for key in ['occupation','expertise','interests','responseStyle']},'PATCH')
        identifier=api('/api/conversations/runs',{'messages':[{'role':'user','content':'Ask me my preferred colour with user.ask. Supply exactly three choices: Red, Green, Blue. After my answer, repeat my exact answer.'}],'parameters':{'maximumTokens':512,'thinkingEffort':'low','seed':7},'tools':['user.ask']},'POST')['id']
        js("import('/api.js').then(async a=>{const c=await import('/conversation-session.js');window.__revisionFollow=new c.ConversationSession(a.sessionClient(),arguments[0]);window.__revisionFollowing=window.__revisionFollow.follow(r=>window.__revisionFollowState=r);return true;})",identifier)
        wait("!!document.querySelector('.user-question')",120)
        assert execute("return document.querySelectorAll('.user-question input[type=radio]').length")==3
        (folder/'question-live-client.png').write_bytes(base64.b64decode(request('GET',f'/session/{session}/screenshot')))
        execute("const t=document.querySelector('#user-question-free');t.value='Violet: fixture browser answer';t.dispatchEvent(new Event('input'));document.querySelector('.user-question form').requestSubmit()")
        wait("!document.querySelector('.user-question') && window.__revisionFollowState?.state==='COMPLETED'",120)
        result=api('/api/conversations/runs/'+identifier);tool=next(e['data']['runId'] for e in result['events'] if e['type']=='tool_start')
        assert api('/api/tools/runs/'+tool)['result']['output']=='Violet: fixture browser answer'
        report['finalModelEchoedAnswer']='Violet' in result['output'];report['liveModelAnswer']=result['output'];report['modelToolScope']=['user.ask']
        report['liveModelQuestionDialogAndFreeText']=True
        return {**report,'webAvailableWithoutSetup':True,'effectiveWidth':execute('return innerWidth')}
    finally:
        js("(async()=>{await window.__revisionFollow?.cancel();delete window.__revisionFollow;delete window.__revisionFollowing;delete window.__revisionFollowState;return true;})()")
        api('/api/profile',{key:original[key] for key in ['displayName','instructions','occupation','expertise','interests','responseStyle']},'PATCH')
        js("import('/theme.js').then(t=>{t.setTheme(arguments[0]||'system');window.__revisionQuestion?.dispose();delete window.__revisionQuestion;return true;})",theme)
        protocol.close()
