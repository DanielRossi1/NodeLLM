"""Own real job: reload view without replay; kill only NodeLLM and preserve saved partial."""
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
parser.add_argument('--report-dir',type=Path,default=Path('build/job-recovery/device'))
parser.add_argument('--port',type=int,default=9346)
args=parser.parse_args();folder=(ROOT/args.report_dir).resolve()
assert folder.is_relative_to(ROOT),'Artifacts must stay inside repository'
folder.mkdir(parents=True,exist_ok=True);os.environ['TMPDIR']=str(ROOT/'build/tmp')
adb=[str(ROOT/'.tools/android-sdk/platform-tools/adb')]
devices=[row.split()[0] for row in subprocess.check_output(adb+['devices'],text=True).splitlines()[1:] if len(row.split())>=2 and row.split()[1]=='device']
assert len(devices)==1,'Connect one authorized phone'
adb+=['-s',devices[0]];source=(ROOT/'tools/eval/job-recovery.js').read_text();page=None;state=None
report={'passed':False,'cases':[]}

def connect():
    subprocess.run(adb+['shell','am','start','-n','nodellm.android/.MainActivity'],check=True,capture_output=True)
    time.sleep(3);view=Page(adb,'nodellm.android',args.port);view.evaluate(source);return view

for phase in ['reload','kill']:
    state=None;case={'phase':phase,'passed':False,'profileRestored':False};backup=folder/f'{phase}-fixture.json'
    try:
        page=connect();state=page.evaluate("__jobRecovery('setup')")
        backup.write_text(json.dumps(state,ensure_ascii=False));backup.chmod(0o600)
        if phase=='reload':
            try:page.evaluate("location.reload();'reload scheduled'")
            except (RuntimeError,ConnectionError):pass
        page.close();page=None
        if phase=='kill':
            require_idle(adb)
            subprocess.run(adb+['shell','am','force-stop','nodellm.android'],check=True,capture_output=True)
        page=connect();case.update(page.evaluate(f"__jobRecovery('verify-{phase}',{json.dumps(state)})"))
        required=['sameJob','noReplay','oneUser','oneAnswer','savedPartial','stableReopen','noPendingChat']
        required+=['completed','exactOutput','notDuplicated'] if phase=='reload' else ['interrupted','partialPreserved','visibleInterrupted']
        case['passed']=all(case.get(key) for key in required)
    except Exception as error:
        case['error']=str(error)
        if state is None and page is not None:
            try:state=page.evaluate('window.__jobRecoveryState || null')
            except Exception:pass
    finally:
        if state is not None:
            if not backup.exists():backup.write_text(json.dumps(state,ensure_ascii=False));backup.chmod(0o600)
            try:
                if page is None:page=connect()
                case['profileRestored']=page.evaluate(f"__jobRecovery('cleanup',{json.dumps(state)})")
            except Exception as error:case['cleanupError']=str(error)
        if page is not None:
            page.close();page=None
        if case['profileRestored']:backup.unlink(missing_ok=True)
        report['cases'].append(case)
        (folder/'report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
    if not case['passed'] or not case['profileRestored']:break
report['passed']=len(report['cases'])==2 and all(case['passed']and case['profileRestored']for case in report['cases'])
(folder/'report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n');print(json.dumps(report,ensure_ascii=False))
if not report['passed']:raise SystemExit('Job recovery target checks failed; inspect report')
