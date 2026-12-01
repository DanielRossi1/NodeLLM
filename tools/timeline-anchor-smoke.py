"""Real DOM anchors with changing estimates and prefix insertion/removal."""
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
parser.add_argument('--report-dir',type=Path,default=Path('build/tool-cards/anchor-cases'))
args=parser.parse_args();os.environ['TMPDIR']=str(ROOT/'build/tmp')
adb=[str(ROOT/'.tools/android-sdk/platform-tools/adb')]
devices=[line.split()[0] for line in subprocess.check_output(adb+['devices'],text=True).splitlines()[1:] if len(line.split())>=2 and line.split()[1]=='device']
assert len(devices)==1,'Connect one authorized phone'
adb+=['-s',devices[0]]
subprocess.run(adb+['shell','am','start','-n','nodellm.android/.MainActivity'],check=True,capture_output=True)
time.sleep(2);page=Page(adb,'nodellm.android',9344);report={'passed':False}
try:
    page.evaluate((ROOT/'tools/eval/timeline-anchor-ui.js').read_text());report.update(page.evaluate('__timelineAnchorSmoke()'))
except Exception as error:
    report.update(page.evaluate('window.__timelineAnchorReport || {}'));report['error']=str(error)
finally:
    page.evaluate('delete window.__toolFixture;delete window.__timelineAnchorSmoke;delete window.__timelineAnchorReport');page.close()
folder=(ROOT/args.report_dir).resolve();assert folder.is_relative_to(ROOT),'Artifacts must stay inside repository';folder.mkdir(parents=True,exist_ok=True)
partial=folder/'report.json.partial';partial.write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n');partial.replace(folder/'report.json')
print(json.dumps(report,ensure_ascii=False))
if not report['passed']:raise SystemExit('Timeline anchor cases failed: inspect fixture report')
