"""Real document input -> chat -> saved history/timestamps, with fixture-only cleanup."""
import json
from pathlib import Path
import subprocess
import sys
import time
ROOT=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ROOT/'tools/eval'))
from cdp import Page
adb=[str(ROOT/'.tools/android-sdk/platform-tools/adb'),'-d']
subprocess.run(adb+['shell','am','start','-n','nodellm.android/.MainActivity'],check=True,capture_output=True)
time.sleep(2)
page=Page(adb,'nodellm.android',9336)
report={'passed':False}
try:
    page.evaluate((ROOT/'tools/eval/attachment-ui.js').read_text())
    report.update(page.evaluate('__attachmentUiSmoke()'))
except Exception as error:
    report.update(page.evaluate('window.__attachmentUiReport || {}'));report['error']=str(error)
finally:
    page.evaluate('delete window.__attachmentUiSmoke;delete window.__attachmentUiReport');page.close()
folder=ROOT/'build/ui-attachments/chat';folder.mkdir(parents=True,exist_ok=True)
partial=folder/'report.json.partial';partial.write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n');partial.replace(folder/'report.json')
print(json.dumps(report,ensure_ascii=False))
if not report['passed']:raise SystemExit('Attachment chat UI failed; inspect fixture report')
