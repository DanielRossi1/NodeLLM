"""Phone check of the Hugging Face flow in Models: search, View files, Info before download, Download with a moving
progress bar, Pause, Resume and Cancel. Nothing is kept: the download is cancelled and the library must be unchanged.
The phone must be idle with NodeLLM in front. Usage: python3 tools/eval/hub_ui_device.py [report-dir] [query]"""
import json, subprocess, sys, time
from pathlib import Path
root = Path(__file__).resolve().parents[2]; sys.path.insert(0, str(root / 'tools/eval'))
from cdp import Page
folder = root / (sys.argv[1] if len(sys.argv) > 1 else 'build/eval-tools/hub-ui'); folder.mkdir(parents=True, exist_ok=True)
query = sys.argv[2] if len(sys.argv) > 2 else 'SmolLM2-135M-Instruct-GGUF'
adb = [str(root / '.tools/android-sdk/platform-tools/adb')]
page = Page(adb, 'nodellm.android', 9379); page.socket.settimeout(120); ev = page.evaluate
api = lambda path, method='GET', body=None: ev("import('/api.js').then(a=>a.request(%s,%s))" % (json.dumps(path), json.dumps({'method': method, **({'body': json.dumps(body)} if body is not None else {})})))
def wait(code, seconds=60, what=None):
    end = time.time() + seconds
    while not ev(code):
        assert time.time() < end, what or code; time.sleep(0.5)
def shot(name): (folder / f'{name}.png').write_bytes(subprocess.check_output(adb + ['exec-out', 'screencap', '-p']))
def progress(): return ev("(()=>{const p=document.querySelector('.download-progress');return p&&!p.hidden?p.textContent:''})()")
def title(): return ev("document.querySelector('.download-progress h3')?.textContent||''")
def click(label):
    """Visible, enabled button of the progress bar, after any previous action finished."""
    wait("[...document.querySelectorAll('.download-progress button')].some(b=>b.textContent===%s&&!b.hidden&&!b.disabled)" % json.dumps(label), 30, label + ' not available')
    ev("[...document.querySelectorAll('.download-progress button')].find(b=>b.textContent===%s&&!b.hidden&&!b.disabled).click()" % json.dumps(label))
report = {'passed': False, 'query': query}
assert ev("document.querySelector('#stop-generation')?.hidden!==false&&!document.querySelector('dialog[open]')"), 'phone in use'
library = sorted(m.get('id') or m.get('file') or json.dumps(m, sort_keys=True) for m in api('/api/admin/models').get('models', []))
try:
    ev("document.querySelector('#main-nav [data-view=models]').click()"); wait("document.body.dataset.view==='models'")
    ev("(()=>{const q=document.querySelector('#model-query');q.value=%s;q.dispatchEvent(new Event('input',{bubbles:true}));document.querySelector('#model-search').requestSubmit();})()" % json.dumps(query))
    wait("document.querySelectorAll('.hub-repository').length>0", 60, 'no search results'); report['repositories'] = ev("[...document.querySelectorAll('.hub-repository h3')].map(h=>h.textContent).slice(0,5)")
    ev("(()=>{const rows=[...document.querySelectorAll('.hub-repository')];(rows.find(r=>/bartowski/i.test(r.textContent))||rows[0]).querySelector('button').click();})()")
    wait("document.querySelectorAll('.hub-variant').length>0", 60, 'View files showed no variants'); shot('1-variants')
    variants = ev("[...document.querySelectorAll('.hub-variant')].map(c=>[c.querySelector('h4').textContent,c.querySelector('p').textContent])"); report['variants'] = variants[:6]
    whole = [i for i in range(len(variants)) if '-of-' not in variants[i][0]]  # split shards cannot be downloaded alone
    size = lambda i: float(variants[i][1].split()[0]) * (1024 if 'GB' in variants[i][1] else 1)
    index = min(whole, key=lambda i: abs(size(i) - 250))  # large enough to pause while it is still downloading
    card = "document.querySelectorAll('.hub-variant')[%d]" % index; report['chosen'] = variants[index]
    ev(card + ".querySelector('button[aria-controls]').click()"); wait(card + ".querySelector('.hub-information').hidden===false", 30)
    info = ev(card + ".querySelector('.hub-information').textContent"); report['info'] = info[:600]; shot('2-info')
    report['infoBeforeDownload'] = all(word in info.lower() for word in ('sha-256', 'revision', 'license')) and title() != 'Downloading model'
    wait(card + ".querySelector('button.primary').textContent==='Download'&&!" + card + ".querySelector('button.primary').disabled", 60)
    ev(card + ".querySelector('button.primary').click()"); time.sleep(1)
    if ev("!!document.querySelector('dialog[open]')"): report['dialog'] = ev("document.querySelector('dialog[open]').textContent.slice(0,300)"); ev("[...document.querySelectorAll('dialog[open] button')].find(b=>/download/i.test(b.textContent)).click()")
    wait("!!document.querySelector('.download-progress')&&!document.querySelector('.download-progress').hidden", 30, 'no progress bar')
    readings = []
    for _ in range(12):
        readings.append(progress()); time.sleep(1.5)
        if len({r for r in readings if '%' in r}) >= 3: break
    report['readings'] = readings; shot('3-progress')
    report['progressMoves'] = len({r.split('%')[0] for r in readings if '%' in r}) >= 2
    click('Pause'); wait("document.querySelector('.download-progress h3').textContent==='Download paused'", 30, 'pause not shown')
    report['paused'] = progress()[:200]; report['pausedError'] = ev("document.querySelector('.download-progress .error').textContent"); shot('4-paused')
    click('Resume'); wait("document.querySelector('.download-progress h3').textContent==='Downloading model'", 30, 'resume not shown')
    before = progress(); time.sleep(4); report['resumed'] = [before[:160], progress()[:160]]
    click('Cancel'); time.sleep(1)
    if ev("!!document.querySelector('dialog[open]')"): ev("[...document.querySelectorAll('dialog[open] button')].find(b=>/cancel download|yes|cancel/i.test(b.textContent)).click()")
    wait("!document.querySelector('.download-progress')||document.querySelector('.download-progress').hidden||/cancel/i.test(document.querySelector('.download-progress').textContent)", 30)
    report['cancelled'] = progress()[:160]; shot('5-cancelled')
finally:
    after = sorted(m.get('id') or m.get('file') or json.dumps(m, sort_keys=True) for m in api('/api/admin/models').get('models', []))
    partials = subprocess.run(adb + ['shell', 'run-as', 'nodellm.android', 'find', 'files', '-name', '*.partial'], capture_output=True, text=True).stdout.split()
    report.update(libraryUnchanged=after == library, partialFiles=partials)
    report['passed'] = bool(report.get('infoBeforeDownload') and report.get('progressMoves') and report.get('paused') and not report.get('pausedError') and report.get('resumed') and report['libraryUnchanged'] and not partials)
    ev("document.querySelector('#main-nav [data-view=chat]').click()")
    (folder / 'report.json').write_text(json.dumps(report, indent=1, ensure_ascii=False)); print(json.dumps(report, indent=1, ensure_ascii=False)); page.close()
