"""Owned headless Firefox session; WebDriver/BiDi, profile and caches stay in one repo directory."""
import base64
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import time
import urllib.request
from bidi import BrowserProtocol

ROOT=Path(__file__).resolve().parents[2]
class Firefox:
    def __init__(self,folder,url,preferences=None):
        self.folder=Path(folder).resolve();assert self.folder.is_relative_to(ROOT)
        self.folder.mkdir(parents=True,exist_ok=True);self.session=None;self.driver=None;self.protocol=None
        self.profile=self.folder/'profile';assert not self.profile.exists();self.profile.mkdir()
        env=os.environ.copy()
        for variable,name in [('TMPDIR','tmp'),('XDG_CACHE_HOME','cache'),('XDG_CONFIG_HOME','config'),('XDG_DATA_HOME','data')]:
            path=self.folder/name;path.mkdir(exist_ok=True);env[variable]=str(path)
        with socket.socket() as reserve:reserve.bind(('127.0.0.1',0));self.port=reserve.getsockname()[1]
        self.log=(self.folder/'driver.log').open('w')
        try:
            self.driver=subprocess.Popen([str(ROOT/'.tools/geckodriver/geckodriver'),'--host','127.0.0.1','--port',str(self.port),'--profile-root',str(self.folder),'--log','fatal'],env=env,stdout=self.log,stderr=self.log)
            end=time.monotonic()+20
            while True:
                try:self.request('GET','/status');break
                except OSError:assert time.monotonic()<end;time.sleep(.15)
            created=self.request('POST','/session',{'capabilities':{'alwaysMatch':{'browserName':'firefox','acceptInsecureCerts':True,'webSocketUrl':True,'moz:firefoxOptions':{'args':['-headless','--no-remote','--profile',str(self.profile)],'prefs':preferences or {}}}}})
            self.session=created['sessionId'];self.version=created['capabilities']['browserVersion'];self.request('POST',f'/session/{self.session}/url',{'url':url})
            self.protocol=BrowserProtocol(created['capabilities']['webSocketUrl']);self.wait("!!document.querySelector('#composer')")
        except BaseException:self.close();raise
    def request(self,method,path,body=None):
        query=urllib.request.Request(f'http://127.0.0.1:{self.port}'+path,data=None if body is None else json.dumps(body).encode(),method=method,headers={'Content-Type':'application/json'})
        with urllib.request.urlopen(query,timeout=120) as response:result=json.load(response)['value']
        if isinstance(result,dict) and 'error' in result:raise RuntimeError(result)
        return result
    def js(self,expression):return json.loads(self.protocol.evaluate('(async()=>JSON.stringify(await ('+expression+')))()'))
    def wait(self,expression,seconds=60):
        end=time.monotonic()+seconds
        while not self.js(expression):assert time.monotonic()<end,expression;time.sleep(.15)
    def reload(self,url):
        self.request('POST',f'/session/{self.session}/url',{'url':url});self.wait("!!document.querySelector('#composer')")
    def screenshot(self,name):
        (self.folder/(name+'.png')).write_bytes(base64.b64decode(self.request('GET',f'/session/{self.session}/screenshot')))
    def close(self):
        if self.protocol:self.protocol.close()
        if self.session:
            try:self.request('DELETE',f'/session/{self.session}')
            except Exception:pass
        if self.driver:self.driver.terminate();self.driver.wait(timeout=15)
        self.log.close()
        if self.profile.exists():shutil.rmtree(self.profile)
