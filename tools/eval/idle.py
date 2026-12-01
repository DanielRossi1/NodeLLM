"""Fail closed before install/restart/instrumentation; observe activity without launching or stopping the app."""
import socket
import time
import subprocess
from .cdp import Page


def require_idle(adb):
    process=subprocess.run(adb+['shell','pidof','nodellm.android'],capture_output=True,text=True,check=False)
    if process.returncode==1 and not process.stdout.strip():return {'processStopped':True}
    if process.returncode!=0 or not process.stdout.strip():raise RuntimeError('Could not establish NodeLLM process state')
    with socket.socket()as listener:
        listener.bind(('127.0.0.1',0));port=listener.getsockname()[1]
    # Right after an install the process restarts before its WebView opens the debugging socket: wait for it, briefly.
    for attempt in range(20):
        try:page=Page(adb,'nodellm.android',port);break
        except RuntimeError as error:
            if 'socket' not in str(error) or attempt==19:raise
            time.sleep(1)
    try:
        page.socket.settimeout(15)
        node=page.evaluate("import('/api.js').then(async a=>({...await a.request('/api/admin/node'),downloadState:(await a.request('/api/admin/models')).download?.state}))")
        activity=node.get('activity')
        if not isinstance(activity,dict) or activity.get('busy')is not False or node.get('engineBusy')is not False:
            raise RuntimeError('NodeLLM work is active or global activity is unavailable; do not install, stop or instrument')
        if node.get('downloadState')not in {'IDLE','PAUSED','FAILED','COMPLETED'}:
            raise RuntimeError('A download is active or its state is unavailable; do not install, stop or instrument')
        return {'processStopped':False,'allActivityIdle':True}
    finally:page.close()
