"""Force-stop only NodeLLM with its own pending fixture, verify no tool replay, restore profile."""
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
from eval.idle import require_idle
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--report-dir',type=Path,default=Path('build/tool-cards/recovery'))
args=parser.parse_args();folder=(ROOT/args.report_dir).resolve()
assert folder.is_relative_to(ROOT),'Artifacts must stay inside repository'
folder.mkdir(parents=True,exist_ok=True);os.environ['TMPDIR']=str(ROOT/'build/tmp')
adb=[str(ROOT/'.tools/android-sdk/platform-tools/adb')]
devices=[row.split()[0] for row in subprocess.check_output(adb+['devices'],text=True).splitlines()[1:] if len(row.split())>=2 and row.split()[1]=='device']
assert len(devices)==1,'Connect one authorized phone'
adb+=['-s',devices[0]];source=(ROOT/'tools/eval/tool-recovery.js').read_text();page=None;state=None
backup=folder/'fixture-state.json';report={'passed':False,'profileRestored':False}

def connect():
    subprocess.run(adb+['shell','am','start','-n','nodellm.android/.MainActivity'],check=True,capture_output=True)
    time.sleep(3);view=Page(adb,'nodellm.android',9343);view.evaluate((ROOT/'tools/eval/tool-fixture.js').read_text());view.evaluate(source);return view

try:
    page=connect();state=page.evaluate("__toolRecovery('setup')")
    backup.write_text(json.dumps(state,ensure_ascii=False));backup.chmod(0o600)
    page.close();page=None
    require_idle(adb)
    subprocess.run(adb+['shell','am','force-stop','nodellm.android'],check=True,capture_output=True)
    page=connect();report.update(page.evaluate(f"__toolRecovery('verify',{json.dumps(state)})"))
    report['passed']=all(report.get(key) for key in ['interrupted','sameRun','noResult','brokerAbsent','profilePersisted','cardInterrupted','noApproval','explicitError','noPendingChat'])
except Exception as error:
    report['error']=str(error)
    if state is None and page is not None:state=page.evaluate('window.__toolRecoveryState || null')
finally:
    if state is not None:
        if page is None:page=connect()
        try:report['profileRestored']=page.evaluate(f"__toolRecovery('cleanup',{json.dumps(state)})")
        except Exception as error:report['cleanupError']=str(error)
    if page is not None:
        page.evaluate('delete window.__toolRecovery;delete window.__toolRecoveryState;delete window.__toolRecoveryPromise');page.close()
    if report['profileRestored']:backup.unlink(missing_ok=True)
(folder/'report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n');print(json.dumps(report,ensure_ascii=False))
if not report['passed']:raise SystemExit('Target recovery failed; inspect report')
