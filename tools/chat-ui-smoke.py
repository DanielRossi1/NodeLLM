"""Drive real UI multi-turn/chat tools on the phone; preserve preferences and remove own fixtures."""
import argparse
import json
from pathlib import Path
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'tools/eval'))
from cdp import Page

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--model-id', help='Explicit verified model to load before the test')
parser.add_argument('--python',action='store_true',help='Ask for Python through the actual Code option')
parser.add_argument('--port', type=int, default=9334)
parser.add_argument('--report-dir', type=Path, default=ROOT / 'build/rolling-work/chat-ui')
args = parser.parse_args()
report_dir = args.report_dir.resolve()
if not report_dir.is_relative_to(ROOT):
    parser.error('Reports must remain inside this repository')
adb = [str(ROOT / '.tools/android-sdk/platform-tools/adb'), '-d']
subprocess.run(adb + ['shell', 'am', 'start', '-n', 'nodellm.android/.MainActivity'], check=True, capture_output=True)
time.sleep(2)
page = Page(adb, 'nodellm.android', args.port)
report = {'passed': False}
try:
    page.evaluate((ROOT / 'tools/eval/chat-ui.js').read_text())
    report.update(page.evaluate(f'__chatUiSmoke({json.dumps(args.model_id)},{json.dumps(args.python)})'))
    report['passed'] = report['recallPassed'] and report['modelToolSandboxAnswer'] and report['latestRequestRetainsInterveningPlainTurn']
except Exception as error:
    # The page-side finally restores the profile only after the pending run ends: stop it and wait for that
    # restore instead of leaving the user's preferences overridden behind a timed-out evaluate.
    page.evaluate("(()=>{const s=document.querySelector('#stop-generation');if(s&&!s.hidden)s.click();})()")
    deadline = time.monotonic() + 180
    while time.monotonic() < deadline and not page.evaluate('!!window.__chatUiReport?.originalProfileRestored'):
        time.sleep(2)
    report.update(page.evaluate('window.__chatUiReport || {}'))
    report['error'] = str(error)
finally:
    page.evaluate('delete window.__chatUiSmoke;delete window.__chatUiReport')
    page.close()
report_dir.mkdir(parents=True, exist_ok=True)
partial = report_dir / 'report.json.partial'
partial.write_text(json.dumps(report, ensure_ascii=False, indent=2)+'\n')
partial.replace(report_dir / 'report.json')
print(json.dumps({k: report.get(k) for k in ['passed','recallPassed','modelToolSandboxAnswer',
    'latestRequestRetainsInterveningPlainTurn','originalProfileRestored','error']}))
if not report['passed']:
    raise SystemExit('Real UI smoke failed; inspect fixture-only report')
