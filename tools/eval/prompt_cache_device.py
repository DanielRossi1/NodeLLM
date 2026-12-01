"""Phone check of KV prefix reuse between requests of the same user (master channel, /api/jobs, active model as found).
The same continuation runs twice at temperature 0: right after its prefix (reuse) and after an unrelated request
(prefix lost). Outputs must match; times and the runtime's reuse count are reported. No preset or profile is changed."""
import json, re, subprocess, sys, time
from pathlib import Path
root = Path(__file__).resolve().parents[2]; sys.path.insert(0, str(root / 'tools/eval'))
from cdp import Page
folder = root / (sys.argv[1] if len(sys.argv) > 1 else 'build/eval-tools/prompt-cache'); folder.mkdir(parents=True, exist_ok=True)
adb = [str(root / '.tools/android-sdk/platform-tools/adb')]
page = Page(adb, 'nodellm.android', 9373); page.socket.settimeout(900); ev = page.evaluate
call = "import('https://nodellm.local/native.js').then(n=>n.request(%s,%s,%s,120000)).then(r=>[r.status,JSON.parse(r.body||'null')])"
def api(method, path, body=None):
    status, data = ev(call % (json.dumps(method), json.dumps(path), json.dumps('' if body is None else json.dumps(body))))
    assert status < 400, (path, status, data); return data
def run(messages):
    started = time.monotonic(); job = api('POST', '/api/jobs', {'messages': messages, 'parameters': PARAMETERS})
    while True:
        state = api('GET', f"/api/jobs/{job['id']}")
        if state['state'] in ('COMPLETED', 'FAILED', 'CANCELLED'): return state, round(time.monotonic() - started, 2)
        time.sleep(0.5)
def reuse_log(): return [int(m.group(1)) for m in re.finditer(r'Prompt cache reused (\d+) of', subprocess.run(adb + ['logcat', '-d', '-s', 'NodeLLM:I'], capture_output=True, text=True).stdout)]
PARAMETERS = {'maximumTokens': 48, 'temperature': 0, 'seed': 7, 'thinkingEffort': 'low'}
TEXT = ' '.join(f'Il paragrafo {i} descrive la rete idrica della città: tubature, pompe, serbatoi e controlli di qualità.' for i in range(60))
history = [{'role': 'user', 'content': 'Leggi questo testo e poi rispondi alle domande.\n\n' + TEXT + '\n\nDi cosa parla il testo, in una frase?'}]
report = {'passed': False}
assert all(j['state'] in ('COMPLETED', 'FAILED', 'CANCELLED') for j in api('GET', '/api/jobs')['jobs']), 'a job is running: the phone is in use'
status = api('GET', '/api/status'); report.update(model=status.get('model'), thermal=status.get('thermalStatus'), batteryC=status.get('batteryTemperatureC'))
subprocess.run(adb + ['logcat', '-c'])
first, report['firstSeconds'] = run(history); answer = first.get('output') or ''
follow = history + [{'role': 'assistant', 'content': answer}, {'role': 'user', 'content': 'Elenca tre componenti citati nel testo.'}]
reused, report['reusedSeconds'] = run(follow); report['reuseCounts'] = reuse_log()
run([{'role': 'user', 'content': 'Scrivi una parola qualsiasi.'}])  # unrelated request: the long prefix is lost
subprocess.run(adb + ['logcat', '-c'])
fresh, report['freshSeconds'] = run(follow); report['freshReuse'] = reuse_log()
report.update(reusedOutput=reused.get('output'), freshOutput=fresh.get('output'), states=[first['state'], reused['state'], fresh['state']])
report['sameOutput'] = reused.get('output') == fresh.get('output')
report['passed'] = report['states'] == ['COMPLETED'] * 3 and report['sameOutput'] and bool(report['reuseCounts']) and max(report['reuseCounts']) > 500
(folder / 'report.json').write_text(json.dumps(report, indent=1, ensure_ascii=False)); print(json.dumps(report, indent=1, ensure_ascii=False)); page.close()
