"""Remembered login through real controls, reload, full Firefox restart and explicit logout."""
import time
from bidi import BrowserProtocol


def check(request,session,fixture,url,profile,set_session,bidi_url):
    protocol=BrowserProtocol(bidi_url)
    def execute(script,*args):
        return request('POST',f'/session/{session}/execute/sync',{'script':script,'args':list(args)})
    def wait(expression):
        end=time.monotonic()+30
        while not execute('return '+expression):
            assert time.monotonic()<end,'Remembered browser access timed out'
            time.sleep(.1)
    def connected():
        return protocol.evaluate("import('/api.js').then(a=>a.connected())")
    def wait_connected():
        end=time.monotonic()+30
        while not connected():
            assert time.monotonic()<end,'Saved access did not reconnect';time.sleep(.1)
    def reload():
        request('POST',f'/session/{session}/refresh',{})
        wait("!!document.querySelector('#composer')")
    def login(remember):
        execute("document.querySelector('[data-view=profile]').click();document.querySelector('[data-preference-section=account]').click();document.querySelector('#profile-access').click()")
        wait("document.querySelector('#login-dialog').open")
        execute("document.querySelector('#api-key').value=arguments[0];document.querySelector('#remember-access').checked=arguments[1];document.querySelector('#login-form').requestSubmit()",fixture['secret'],remember)
        wait("!document.querySelector('#login-dialog').open")
        wait("document.querySelector('#profile-name').textContent==='Client di prova'")
    def owner():
        return protocol.evaluate("import('/api.js').then(a=>a.request('/api/session')).then(s=>s.userId)")
    try:
        report={'passed':False}
        assert connected();assert execute("return localStorage.getItem('nodellm-client-access-v1')===null")
        reload();assert not connected();report['sessionOnlyDefault']=True
        execute("document.querySelector('[data-view=profile]').click();document.querySelector('[data-preference-section=account]').click();document.querySelector('#profile-access').click()")
        wait("document.querySelector('#login-dialog').open")
        assert execute("return !document.querySelector('#remember-access').checked")
        execute("document.querySelector('#login-close').click()")
        login(True);assert owner()==fixture['userId'];report['explicitOptIn']=True
        assert execute("return document.querySelector('#api-key').value==='' && location.href.indexOf(arguments[0])<0",fixture['secret'])
        reload();wait_connected();assert owner()==fixture['userId'];report['reloadRestores']=True
        # Close the browser process, then create a new session with exactly its repository-owned profile.
        protocol.close();protocol=None
        request('DELETE',f'/session/{session}');session=None;set_session(None)
        created=request('POST','/session',{'capabilities':{'alwaysMatch':{'browserName':'firefox','acceptInsecureCerts':True,'webSocketUrl':True,
            'moz:firefoxOptions':{'args':['-headless','--no-remote','--profile',str(profile)]}}}})
        session=created['sessionId'];set_session(session)
        request('POST',f'/session/{session}/url',{'url':url});wait("!!document.querySelector('#composer')")
        protocol=BrowserProtocol(created['capabilities']['webSocketUrl'])
        wait_connected();assert owner()==fixture['userId'];report['browserRestartRestores']=True
        execute("document.querySelector('[data-view=profile]').click();document.querySelector('[data-preference-section=account]').click();document.querySelector('#profile-access').click();document.querySelector('#app-confirm-ok').click()")
        wait("localStorage.getItem('nodellm-client-access-v1')===null");assert not connected();reload();assert not connected();report['logoutForgets']=True
        bad=fixture['secret'][:-1]+('b' if fixture['secret'][-1]!='b' else 'c')
        execute("localStorage.setItem('nodellm-client-access-v1',JSON.stringify({version:1,secret:arguments[0]}))",bad)
        reload();wait("localStorage.getItem('nodellm-client-access-v1')===null");assert not connected();report['invalidKeyRemoved']=True
        login(False);assert connected();assert execute("return localStorage.getItem('nodellm-client-access-v1')===null")
        report.update(passed=True,keyNotInUrlOrInput=True,temporaryUserOnly=True)
        return report
    finally:
        if protocol is not None:protocol.close()
