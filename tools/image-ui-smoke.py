"""Image attachment controls and flow in the app's own debuggable WebView (run under the shared phone lock, one phase per call).
  python3 tools/image-ui-smoke.py controls TAG | caps | models | load MODEL WANT_IMAGE_INPUT [CONTEXT] | chat FIXTURE.png TAG [THIRD_QUESTION]
MODEL is an installed model id, file name or display name; an unknown one fails at once, listing the installed models.
Screenshots (adb screencap of the app only) go to build/x10/vision/p56-shots/; the chat phase deletes its own chat and attachments."""
import base64, json, subprocess, sys, time
from pathlib import Path
ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'tools/eval'))
from cdp import Page
ADB = [str(ROOT / '.tools/android-sdk/platform-tools/adb'), '-d']
SHOTS = ROOT / 'build/x10/vision/p56-shots'

def shot(tag, page):
    """adb screencap of the app when it is on screen; the page's own CDP capture when the phone is locked (a locked screen shows only the lock)."""
    SHOTS.mkdir(parents=True, exist_ok=True)
    locked = 'mDreamingLockscreen=true' in subprocess.run(ADB + ['shell', 'dumpsys', 'window'], capture_output=True, text=True).stdout or 'isStatusBarKeyguard=true' in subprocess.run(ADB + ['shell', 'dumpsys', 'window'], capture_output=True, text=True).stdout
    if not locked:
        (SHOTS / f'{tag}.png').write_bytes(subprocess.run(ADB + ['exec-out', 'screencap', '-p'], check=True, capture_output=True).stdout); return 'screencap'
    page.socket.settimeout(25); page.sequence += 1; page._send({'id': page.sequence, 'method': 'Page.captureScreenshot', 'params': {'format': 'png', 'fromSurface': False}})
    try:
        while True:
            message = page._receive()
            if message.get('id') == page.sequence:
                (SHOTS / f'{tag}.png').write_bytes(base64.b64decode(message['result']['data'])); return 'cdp'
    except OSError:
        return 'no screenshot: the phone is locked and the page does not paint'
    finally:
        page.socket.settimeout(900)

def open_page():
    subprocess.run(ADB + ['shell', 'am', 'start', '-n', 'nodellm.android/.MainActivity'], check=True, capture_output=True)
    time.sleep(2)
    page = Page(ADB, 'nodellm.android', 9341)
    page.evaluate((ROOT / 'tools/eval/image-ui.js').read_text())
    return page

def main(argv):
    phase, page, out = argv[0], open_page(), {}
    run = lambda call: page.evaluate(f'__imageUi.{call}')
    try:
        if phase == 'controls':
            out = run('controls()'); out['shot'] = shot(argv[1], page)
        elif phase == 'caps':
            out = run('capabilities()')
        elif phase == 'models':
            out = run('models()')
        elif phase == 'load':
            try: target = run(f'resolve({json.dumps(argv[1])})')  # a model id, file name or display name: fail at once when none matches
            except RuntimeError as error: sys.exit(f'load: {error}')
            run(f'load({json.dumps(target["id"])}, {int(argv[3]) if len(argv) > 3 else 0})'); want = argv[2] == 'true'; end = time.time() + (600 if want else 900)
            while time.time() < end:
                try: out = run('capabilities()')
                except RuntimeError: out = {}
                if out.get('runtimeReady') and out.get('model') in target['names'] and out.get('imageInput') == want: break
                time.sleep(5)
            out['wanted'] = want
        elif phase == 'chat':
            png = base64.b64encode(Path(argv[1]).read_bytes()).decode(); tag = argv[2]
            out['attach'] = run(f'attach({json.dumps(png)}, "fixture-shapes.png")'); shot(f'{tag}-1-attached', page)
            out['turn1'] = run('send("How many circles and how many squares are in the image? Answer briefly.")'); shot(f'{tag}-2-answer', page)
            out['turn2'] = run('send("What color are the squares? Answer briefly.")')
            if len(argv) > 3: out['turn3'] = run(f'send({json.dumps(argv[3])})')
            out['reopen'] = run('reopen()'); shot(f'{tag}-3-reopened', page)
    finally:
        if phase == 'chat': out['finish'] = run('finish()')
        page.close()
    print(json.dumps(out, ensure_ascii=False, indent=1))

main(sys.argv[1:])
