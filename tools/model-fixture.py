"""Select a discovered local test model and restore the original without altering its preset."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import time
ROOT=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ROOT/'tools/eval'))
from cdp import Page
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--match',help='Case-insensitive model metadata substring')
parser.add_argument('--restore',action='store_true')
parser.add_argument('--state',type=Path,required=True)
args=parser.parse_args();state=(ROOT/args.state).resolve()
assert state.is_relative_to(ROOT),'State must stay inside repository'
os.environ['TMPDIR']=str(ROOT/'build/tmp')
adb=[str(ROOT/'.tools/android-sdk/platform-tools/adb')]
devices=[r.split()[0]for r in subprocess.check_output(adb+['devices'],text=True).splitlines()[1:]if len(r.split())>=2 and r.split()[1]=='device']
assert len(devices)==1,'Connect one authorized phone'
adb+=['-s',devices[0]]
subprocess.run(adb+['shell','am','start','-n','nodellm.android/.MainActivity'],check=True,capture_output=True)
time.sleep(2);page=Page(adb,'nodellm.android',9348);page.socket.settimeout(30)
try:
 library=page.evaluate("(async()=>{const a=await import('/api.js');return a.request('/api/admin/models')})()")
 if args.restore:
  record=json.loads(state.read_text());assert record.get('original') is not None,'Invalid fixture backup: original model was not loaded; recover from documented configuration'
  chosen=next(m for m in library['models']if m['id']==record['original'])
 else:
  assert library['active'] is not None,'No loaded original model: wait for restore before selecting a fixture'
  assert args.match,'Specify --match or --restore'
  matches=[m for m in library['models']if args.match.lower()in json.dumps([m['displayName'],m.get('descriptor')]).lower()]
  assert len(matches)==1,'Model metadata selection must be unambiguous'
  chosen=matches[0];state.parent.mkdir(parents=True,exist_ok=True)
  if state.exists():
   prior=json.loads(state.read_text());assert prior.get('original') is not None,'Invalid fixture backup: original was not loaded'
   assert prior['fixture']==chosen['id'],'An existing fixture selection must be restored first'
  else:state.write_text(json.dumps({'original':library['active'],'fixture':chosen['id']})+'\n')
 if library['active']!=chosen['id']:
  result=page.evaluate(f"(async()=>{{const a=await import('/api.js'),q=await a.request('/api/admin/queue');if(!Array.isArray(q.jobs)||q.jobs.some(j=>['RUNNING','QUEUED'].includes(j.state)))throw Error('Do not change model during user work');return a.request('/api/admin/models/{chosen['id']}/load',{{method:'POST',body:'{{}}'}})}})()")
  deadline=time.monotonic()+120
  while True:
   current=page.evaluate("(async()=>{const a=await import('/api.js');return {library:await a.request('/api/admin/models'),caps:await a.request('/api/capabilities')}})()")
   if current['library']['task'].get('state')=='FAILED':raise RuntimeError(current['library']['task'].get('message'))
   if current['library']['active']==chosen['id']and current['caps']['models']and current['library']['task'].get('state')!='LOADING':break
   assert time.monotonic()<deadline,'Model load timeout';time.sleep(.3)
 print(json.dumps({'selected':chosen['displayName'],'restored':args.restore}))
 if args.restore:state.unlink()
finally:page.close()
