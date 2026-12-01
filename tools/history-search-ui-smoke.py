"""Exercise title/body search, bounded paging, filters, versions and focus on native UI."""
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
parser.add_argument('--report-dir',type=Path,default=Path('build/history-search/native'))
args=parser.parse_args();folder=(ROOT/args.report_dir).resolve()
assert folder.is_relative_to(ROOT),'Artifacts stay in repository'
folder.mkdir(parents=True,exist_ok=True);os.environ['TMPDIR']=str(ROOT/'build/tmp')
adb=[str(ROOT/'.tools/android-sdk/platform-tools/adb')]
devices=[row.split()[0]for row in subprocess.check_output(adb+['devices'],text=True).splitlines()[1:]if len(row.split())>=2 and row.split()[1]=='device']
assert len(devices)==1,'Connect exactly one authorized phone'
adb+=['-s',devices[0]]
subprocess.run(adb+['shell','am','start','-f','0x20000000','-n','nodellm.android/.MainActivity'],check=True,capture_output=True)
time.sleep(3);page=Page(adb,'nodellm.android',9349);report={'passed':False}
try:
 page.evaluate((ROOT/'tools/eval/history-search-ui.js').read_text());report.update(page.evaluate('__historySearchSmoke()'))
 if report.get('passed'):
  page.evaluate("(async()=>{document.querySelector('#history-toggle').click();const s=document.querySelector('#history-search');s.value='Search preview '+crypto.randomUUID();s.dispatchEvent(new Event('input'));await new Promise(r=>setTimeout(r,500));return true})()")
  image=subprocess.check_output(adb+['exec-out','screencap','-p'],timeout=30);assert image.startswith(b'\x89PNG\r\n\x1a\n');(folder/'drawer.png').write_bytes(image)
  page.evaluate("document.querySelector('#history-close').click();true")
except Exception as error:
 report.update(page.evaluate('window.__historySearchReport || {}'));report['error']=str(error);report['passed']=False
finally:
 page.close();partial=folder/'report.json.partial';partial.write_text(json.dumps(report,indent=2,ensure_ascii=False)+'\n');partial.replace(folder/'report.json')
print(json.dumps(report,ensure_ascii=False))
if not report['passed'] or not report.get('profileRestored'):raise SystemExit('History search target smoke failed')
