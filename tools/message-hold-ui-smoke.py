"""Exercise message long press, contextual actions and exchange deletion on real native UI."""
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
parser.add_argument('--report-dir',type=Path,default=Path('build/message-hold/native'))
args=parser.parse_args();folder=(ROOT/args.report_dir).resolve()
assert folder.is_relative_to(ROOT),'Artifacts stay in repository'
folder.mkdir(parents=True,exist_ok=True);os.environ['TMPDIR']=str(ROOT/'build/tmp')
adb=[str(ROOT/'.tools/android-sdk/platform-tools/adb')]
devices=[row.split()[0]for row in subprocess.check_output(adb+['devices'],text=True).splitlines()[1:]if len(row.split())>=2 and row.split()[1]=='device']
assert len(devices)==1,'Connect exactly one authorized phone'
adb+=['-s',devices[0]]
subprocess.run(adb+['shell','am','start','-n','nodellm.android/.MainActivity'],check=True,capture_output=True)
time.sleep(3);page=Page(adb,'nodellm.android',9351);report={'passed':False}
try:
 page.evaluate((ROOT/'tools/eval/message-hold-ui.js').read_text());report.update(page.evaluate('__messageHoldSmoke()'))
except Exception as error:
 report.update(page.evaluate('window.__messageHoldReport || {}'));report['error']=str(error);report['passed']=False
finally:
 page.close();partial=folder/'report.json.partial';partial.write_text(json.dumps(report,indent=2,ensure_ascii=False)+'\n');partial.replace(folder/'report.json')
print(json.dumps(report,ensure_ascii=False))
if not report['passed'] or not report.get('profileRestored'):raise SystemExit('Message hold target smoke failed')
