"""Real WebView viewport, focus, variable heights and model streaming over a 2048-record fixture."""
import argparse
import re
import json
import os
from pathlib import Path
import subprocess
import sys
import time
import uuid
ROOT=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ROOT/'tools/eval'))
from cdp import Page
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--report-dir',type=Path,default=Path('build/chat-timeline/chat'))
parser.add_argument('--resume',action='store_true',help='Observe an existing fixture by its recorded title without starting another')
args=parser.parse_args();os.environ['TMPDIR']=str(ROOT/'build/tmp')
adb=[str(ROOT/'.tools/android-sdk/platform-tools/adb')]
devices=[line.split()[0] for line in subprocess.check_output(adb+['devices'],text=True).splitlines()[1:] if len(line.split())>=2 and line.split()[1]=='device']
assert len(devices)==1,'Connect one authorized phone'
adb+=['-s',devices[0]]
if not args.resume:subprocess.run(adb+['shell','am','start','-f','0x20000000','-n','nodellm.android/.MainActivity'],check=True,capture_output=True)
locked=subprocess.check_output(adb+['shell','dumpsys','window'],text=True)
assert not re.search(r'(?:mShowingLockscreen|isStatusBarKeyguard|mDreamingLockscreen)=true',locked),'Unlock phone before visible timeline regression'
folder=ROOT/args.report_dir;folder.mkdir(parents=True,exist_ok=True)
def save(report):
    partial=folder/'report.json.partial';partial.write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n');partial.replace(folder/'report.json')
time.sleep(2);page=Page(adb,'nodellm.android',9339);page.socket.settimeout(30)
report=json.loads((folder/'report.json').read_text()) if args.resume else {'passed':False,'fixtureTitle':f'Viewport-{uuid.uuid4()}'}
report.pop('error',None);report.pop('cleanupNeedsRecovery',None);save(report);owned=False
try:
    if args.resume:
        assert page.evaluate('window.__timelineFixtureTitle')==report['fixtureTitle'],'Existing page fixture differs: do not start or clean up unrelated work'
        owned=True
    else:
        assert page.evaluate('window.__timelineDone===false') is not True,'A viewport fixture is already running; use --resume with its recorded report'
        owned=True
        page.evaluate(f'window.__timelineFixtureTitle={json.dumps(report["fixtureTitle"])}');page.evaluate((ROOT/'tools/eval/timeline-ui.js').read_text())
        page.evaluate("window.__timelineDone=false;window.__timelineSmoke().catch(error=>{window.__timelineReport={...window.__timelineReport,passed:false,error:String(error)};}).finally(()=>{window.__timelineDone=true;});'started'")
        owned=True
    deadline=time.monotonic()+600
    while True:
        state=page.evaluate('({done:window.__timelineDone,report:window.__timelineReport})');report.update(state.get('report') or {});save(report)
        if state['done']:break
        if time.monotonic()>deadline:raise TimeoutError('Timeline UI exceeded 10 minutes; inspect its recorded fixture before recovery')
        time.sleep(.5)
except Exception as error:
    try:
        if owned:report.update(page.evaluate('window.__timelineReport || {}'))
    except Exception:report['pageReportUnavailable']=True
    report['error']=str(error)
finally:
    try:
        if owned:
            if not page.evaluate('window.__timelineDone===true'):report['cleanupNeedsRecovery']=True
            else:page.evaluate('delete window.__timelineSmoke;delete window.__timelineReport;delete window.__timelineDone;delete window.__timelineFixtureTitle')
    except Exception:report['cleanupNeedsRecovery']=True
    finally:page.close()
save(report)
print(json.dumps(report,ensure_ascii=False))
if not report['passed']:raise SystemExit('Timeline UI failed: inspect fixture report')
