"""Observe the native master's allocation preview after the isolated LAN client's real run."""
import json
import subprocess
from cdp import Page


def check(root):
    adb=[str(root/'.tools/android-sdk/platform-tools/adb')]
    devices=[line.split()[0] for line in subprocess.check_output(adb+['devices'],text=True).splitlines()[1:]
             if len(line.split())>=2 and line.split()[1]=='device']
    assert len(devices)==1
    page=Page(adb+['-s',devices[0]],'nodellm.android',9368)
    page.socket.settimeout(25)
    try:
        result=page.evaluate("""(async()=>{
          const a=await import('/api.js'),library=await a.request('/api/admin/models');
          const preset=await a.request(`/api/admin/models/${library.active}/preset`);
          const preview=await a.request(`/api/admin/models/${library.active}/memory`,{method:'POST',
            body:JSON.stringify({contextSize:preset.contextSize,kvCache:preset.kvCache})});
          return {engine:library.engineMemory,preview};
        })()""")
        assert result['engine']['cacheInitialized']
        assert result['preview']['measuredWeights']
        assert result['preview']['weightsBytes']>=result['engine']['weightsBufferBytes']>0
        assert result['preview']['kvBytes']==result['engine']['kvBufferBytes']>0
        return {'passed':True,'observedModelBuffersUsed':True,'actualCacheMatchesPreview':True,**result}
    finally:
        page.close()
