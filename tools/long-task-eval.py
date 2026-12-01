"""Run long Work-style tasks on the phone through the master channel and measure truncation, time and quality.

Each configuration temporarily sets the active model preset (context, output, KV cache) and reloads it;
the original preset is restored and verified at the end. Thinking effort is sent per request, so the
user's profile is never modified. The phone must not be in use (no response running).
"""
import argparse
import json
from pathlib import Path
import subprocess
import sys
import time

root = Path(__file__).resolve().parents[1]; sys.path.insert(0, str(root / 'tools/eval'))
from cdp import Page
from checks import split_reasoning
from long_tasks import TASKS
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--report-dir', type=Path, default=Path('build/long-tasks'))
parser.add_argument('--config', action='append', required=True, help='context:output:kv:effort[:repeatPenalty:repeatLastN[:seed]], e.g. 8192:4096:F16:high:1.1:256; auto:kv:effort for RAM-derived limits')
parser.add_argument('--task', action='append', help='task names (default: all)')
args = parser.parse_args(); folder = (root / args.report_dir).resolve(); folder.mkdir(parents=True, exist_ok=True)
adb = [str(root / '.tools/android-sdk/platform-tools/adb')]
page = Page(adb, 'nodellm.android', 9349); page.socket.settimeout(1200); ev = page.evaluate
ev((root / 'tools/eval/page.js').read_text())
call = "import('https://nodellm.local/native.js').then(n=>n.request(%s,%s,%s,120000)).then(r=>[r.status,JSON.parse(r.body||'null')])"
def api(method, path, body=None):
    status, data = ev(call % (json.dumps(method), json.dumps(path), json.dumps('' if body is None else json.dumps(body))))
    assert status < 400, (path, status, data); return data
def wait_ready(model):
    for _ in range(300):
        library = api('GET', '/api/admin/models')
        if library['active'] == model and library['task']['state'] == 'READY': return
        assert library['task']['state'] != 'FAILED', library['task']; time.sleep(2)
    raise TimeoutError('model did not load')
def memory():
    status = api('GET', '/api/status'); keys = [k for k in status if any(w in k.lower() for w in ('rss', 'pss', 'memory', 'ram'))]
    return {k: status[k] for k in keys}
def battery(): return subprocess.run(adb + ['shell', 'dumpsys', 'battery'], capture_output=True, text=True).stdout.split('temperature:')[1].split()[0]

assert not api('GET', '/api/jobs')['jobs'] or all(j['state'] in ('COMPLETED', 'FAILED', 'CANCELLED') for j in api('GET', '/api/jobs')['jobs']), 'a job is running: the phone is in use'
library = api('GET', '/api/admin/models'); model = library['active']; assert model, 'no active model'
original = api('GET', f'/api/admin/models/{model}/preset'); (folder / 'original-preset.json').write_text(json.dumps(original))
report = {'model': next(m['displayName'] for m in library['models'] if m['id'] == model), 'runs': []}
tasks = [t for t in TASKS if not args.task or t[0] in args.task]
try:
    for spec in args.config:
        if spec.startswith('auto:'):
            _, kv, effort, *extra = spec.split(':'); preset = {**original, 'kvCache': kv, 'automatic': True}
        else:
            context, output, kv, effort, *extra = spec.split(':'); context, output = int(context), int(output)
            preset = {**original, 'automatic': False, 'contextSize': context, 'kvCache': kv, 'generation': {**original['generation'], 'maximumTokens': output}}
        sampling = {'seed': int(extra[2]) if len(extra) > 2 else 7, **({'repeatPenalty': float(extra[0]), 'repeatLastN': int(extra[1])} if len(extra) >= 2 else {})}
        api('PUT', f'/api/admin/models/{model}/preset', preset); api('POST', f'/api/admin/models/{model}/load', {}); wait_ready(model)
        loaded = memory(); capabilities = api('GET', '/api/capabilities')['models'][0]
        loaded.update(contextSize=capabilities['contextSize'], maximumTokens=capabilities['defaultGeneration']['maximumTokens'])
        for name, prompt, check in tasks:
            body = {'messages': [{'role': 'user', 'content': prompt}], 'parameters': {'thinkingEffort': effort, **sampling}}
            started_temperature = battery(); result = ev('__nodellmEval.generate(%s)' % json.dumps(body))
            text = result.get('output') or ''; reasoning, answer = split_reasoning(text)
            outcome = result.get('outcome') or {}
            run = {'config': spec, 'task': name, 'reason': outcome.get('reason'), 'promptTokens': outcome.get('promptTokens'),
                   'completionTokens': outcome.get('completionTokens'), 'reasoningChars': len(reasoning or ''), 'answerChars': len(answer),
                   'minutes': round((result.get('totalMs') or 0) / 60000, 2), 'firstTokenSeconds': round((result.get('firstMs') or 0) / 1000, 1),
                   'batteryStart': started_temperature, 'batteryEnd': battery(), 'memoryAfterLoad': loaded, 'memoryAfter': memory(),
                   'error': result.get('error'), 'reasoningClosedByEngine': '\n</think>\n\n' in text}
            run['check'] = check(answer, lambda code: ev('__nodellmEval.execute(%s)' % json.dumps(code))) if outcome.get('reason') == 'STOP' else {'passed': False, 'reason': 'not finished'}
            (folder / f"{spec.replace(':', '_')}-{name}.txt").write_text(text)
            report['runs'].append(run); print(json.dumps(run), flush=True)
            (folder / 'report.json').write_text(json.dumps(report, indent=1))
finally:
    api('PUT', f'/api/admin/models/{model}/preset', original); api('POST', f'/api/admin/models/{model}/load', {}); wait_ready(model)
    report['presetRestored'] = api('GET', f'/api/admin/models/{model}/preset') == original
    (folder / 'report.json').write_text(json.dumps(report, indent=1)); print(json.dumps({'presetRestored': report['presetRestored']})); page.close()
