"""Real model to rendered LaTeX; preserve model/preset/profile and remove only the owned chat."""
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
parser.add_argument('--report-dir',type=Path,default=Path('build/math-render/model'))
args=parser.parse_args();folder=(ROOT/args.report_dir).resolve();assert folder.is_relative_to(ROOT)
folder.mkdir(parents=True,exist_ok=True);os.environ['TMPDIR']=str(ROOT/'build/tmp')
adb=[str(ROOT/'.tools/android-sdk/platform-tools/adb')]
devices=[r.split()[0]for r in subprocess.check_output(adb+['devices'],text=True).splitlines()[1:]if len(r.split())>=2 and r.split()[1]=='device'];assert len(devices)==1
adb+=['-s',devices[0]];subprocess.run(adb+['shell','am','start','-n','nodellm.android/.MainActivity'],check=True,capture_output=True)
time.sleep(3);page=Page(adb,'nodellm.android',9351);state=None;report={'passed':False};backup=folder/'fixture.json'
try:
 page.evaluate((ROOT/'tools/eval/math-model.js').read_text());state=page.evaluate("__mathModel('setup')");backup.write_text(json.dumps(state,ensure_ascii=False));backup.chmod(0o600);report.update(state['report'])
 image=subprocess.check_output(adb+['exec-out','screencap','-p'],timeout=30);assert image.startswith(b'\x89PNG\r\n\x1a\n');(folder/'answer.png').write_bytes(image)
except Exception as error:
 report['passed']=False;report['error']=str(error)
 try:state=page.evaluate('window.__mathModelState || null')
 except Exception:pass
finally:
 if state:
  if not backup.exists():backup.write_text(json.dumps(state,ensure_ascii=False));backup.chmod(0o600)
  try:report['profileRestored']=page.evaluate(f"__mathModel('cleanup',{json.dumps(state)})")
  except Exception as error:report['cleanupError']=str(error)
  if report.get('profileRestored'):backup.unlink(missing_ok=True)
 page.close();(folder/'report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
print(json.dumps(report,ensure_ascii=False))
if not report['passed']or not report.get('profileRestored'):raise SystemExit('Real model math check failed; inspect retained evidence')
