"""Phone check of Save image / Share for model drawings: PNG rendered in the real WebView, Android share sheet and
document picker opened through the native channel, then dismissed with Back (nothing is written to user storage).
The phone must be idle with NodeLLM in front. Usage: python3 tools/eval/export_device.py [report-dir]"""
import json, subprocess, sys, time
from pathlib import Path
root = Path(__file__).resolve().parents[2]; sys.path.insert(0, str(root / 'tools/eval'))
from cdp import Page
folder = root / (sys.argv[1] if len(sys.argv) > 1 else 'build/eval-tools/export'); folder.mkdir(parents=True, exist_ok=True)
adb = [str(root / '.tools/android-sdk/platform-tools/adb')]
page = Page(adb, 'nodellm.android', 9369); page.socket.settimeout(60); ev = page.evaluate
def top():
    text = subprocess.run(adb + ['shell', 'dumpsys', 'activity', 'activities'], capture_output=True, text=True).stdout
    return text.split('topResumedActivity=')[1].split('\n')[0] if 'topResumedActivity=' in text else ''  # none during transitions
def shot(name): (folder / f'{name}.png').write_bytes(subprocess.check_output(adb + ['exec-out', 'screencap', '-p']))
def back_to_app():
    """One Back at a time, only while a system sheet of this test is in front: never leaves NodeLLM."""
    for _ in range(4):
        if wait_top(lambda t: 'nodellm.android/.MainActivity' in t, 2): return True
        if not any(name in top().lower() for name in ('chooser', 'resolver', 'intentresolver', 'documentsui')): return False
        subprocess.run(adb + ['shell', 'input', 'keyevent', '4'])
    return wait_top(lambda t: 'nodellm.android/.MainActivity' in t, 3)
def wait_top(test, seconds=10):
    end = time.time() + seconds
    while time.time() < end:
        if test(top()): return True
        time.sleep(0.5)
    return False
report = {'passed': False}
assert 'nodellm.android/.MainActivity' in top() and ev("document.querySelector('#stop-generation')?.hidden!==false&&!document.querySelector('dialog[open]')"), 'phone in use'
SPEC = {'type': 'bar', 'title': 'Vendite 2026', 'x': ['Q1', 'Q2', 'Q3', 'Q4'], 'series': [{'name': '2025', 'values': [12, 18, 9, 22]}, {'name': '2026', 'values': [15, 21, 14, 25]}], 'unit': 'k€'}
SETUP = """(async()=>{const m=await import('/message-markdown.js'),x=await import('/message-export.js');const box=document.createElement('div');box.id='export-fixture';
box.style.cssText='position:fixed;left:-2000px;top:0;width:600px';document.body.append(box);m.render(box,'```chart\\n'+%s+'\\n```');
const blob=await x.render(box.querySelector('figure'));const bytes=new Uint8Array(await blob.arrayBuffer());const bitmap=await createImageBitmap(blob);
window.__exportBlob=blob;return JSON.stringify({type:blob.type,bytes:bytes.length,magic:[...bytes.slice(0,8)],width:bitmap.width,height:bitmap.height,
buttons:[...box.querySelectorAll('.export-actions button')].map(b=>b.textContent)});})()"""
try:
    rendered = json.loads(ev(SETUP % json.dumps(json.dumps(SPEC))))
    report['png'] = rendered
    png_ok = rendered['type'] == 'image/png' and rendered['magic'] == [137, 80, 78, 71, 13, 10, 26, 10] and rendered['width'] >= 1000 and rendered['bytes'] > 5000
    # Share: the native channel opens Android's chooser; dismiss it with Back.
    ev("window.__share=import('/message-export.js').then(x=>x.deliver(window.__exportBlob,'Vendite-2026.png',true)).then(r=>window.__shareResult=r,e=>window.__shareResult='error: '+e.message);0")
    report['shareSheet'] = wait_top(lambda t: 'Chooser' in t or 'Resolver' in t or 'intentresolver' in t.lower()); shot('share-sheet')
    report['shareTop'] = top()
    if report['shareSheet']: back_to_app()
    report['shareResult'] = ev("window.__shareResult||null")
    listing = subprocess.run(adb + ['shell', 'run-as', 'nodellm.android', 'find', 'cache/shared', '-name', '*.png'], capture_output=True, text=True).stdout.split()
    shared = subprocess.run(adb + ['exec-out', 'run-as', 'nodellm.android', 'cat', sorted(listing)[-1]], capture_output=True).stdout if listing else b''
    (folder / 'shared.png').write_bytes(shared); report['sharedFile'] = {'path': sorted(listing)[-1] if listing else None, 'bytes': len(shared), 'png': shared[:8] == bytes([137, 80, 78, 71, 13, 10, 26, 10])}
    # Save: the system document picker; Back cancels, so nothing is written.
    ev("window.__saveResult=null;import('/message-export.js').then(x=>x.deliver(window.__exportBlob,'Vendite-2026.png',false)).then(r=>window.__saveResult=r,e=>window.__saveResult='error: '+e.message);0")
    report['picker'] = wait_top(lambda t: 'documentsui' in t.lower()); shot('save-picker')
    report['pickerTop'] = top()
    if report['picker']: back_to_app()
    end = time.time() + 10
    while ev("window.__saveResult") is None and time.time() < end: time.sleep(0.5)
    report['saveResult'] = ev("window.__saveResult")
    report['passed'] = png_ok and report['sharedFile']['png'] and report['shareSheet'] and report['shareResult'] == 'shared' and report['picker'] and report['saveResult'] == 'cancelled'
finally:
    ev("document.querySelector('#export-fixture')?.remove();delete window.__exportBlob;0")
    report['backInApp'] = 'nodellm.android/.MainActivity' in top()
    (folder / 'report.json').write_text(json.dumps(report, indent=1)); print(json.dumps(report, indent=1)); page.close()
