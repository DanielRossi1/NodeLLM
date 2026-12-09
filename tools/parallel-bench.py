"""Measure aggregate generation speed on the phone with 1..N concurrent client requests (Parallel requests setting).

Creates a temporary client key and restores the original Parallel requests value; the key is revoked and its user
purged at the end. Run only after `bash tools/phone-guard.sh` succeeded, and serialise the whole run with the phone lock:
`flock build/gpu-bench/phone.lock python3 -I tools/parallel-bench.py`.
"""
import argparse
import concurrent.futures
import json
from pathlib import Path
import ssl
import subprocess
import sys
import time
import urllib.error
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'tools/eval'))
from cdp import Page
from stats_util import write_json_atomic

PROMPTS = ['Explain how a refrigerator works.', 'Write a short story about a lighthouse keeper.',
           'Describe the water cycle for a child.', 'List the pros and cons of electric cars.',
           'Explain what a hash table is.', 'Describe a walk through an autumn forest.',
           'How do vaccines train the immune system?', 'Summarize the history of the printing press.']

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--lanes', default='1,2,4', help='Parallel requests values to measure')
parser.add_argument('--tokens', type=int, default=128)
parser.add_argument('--port', type=int, default=9341)
parser.add_argument('--report', type=Path, default=ROOT / 'build/gpu-bench/parallel-bench.json')
args = parser.parse_args()
adb = [str(ROOT / '.tools/android-sdk/platform-tools/adb'), '-d']
page = Page(adb, 'nodellm.android', args.port)
CALL = "(async()=>{const n=await import('https://nodellm.local/native.js');const r=await n.request(%s,%s,%s);" \
       "return {status:r.status,body:JSON.parse(r.body||'null')};})()"


def admin(method, path, body=None, patience=600):
    deadline = time.monotonic() + patience
    while True:  # NODE_BUSY: another conversation runs; wait for it instead of failing or interrupting it
        reply = page.evaluate(CALL % (json.dumps(method), json.dumps(path), json.dumps(json.dumps(body) if body else '')))
        if reply['status'] != 409 or (reply['body'] or {}).get('code') != 'NODE_BUSY' or time.monotonic() > deadline:
            break
        time.sleep(3)
    if reply['status'] >= 400:
        raise RuntimeError(f'{method} {path}: {reply}')
    return reply['body']


def wait_lanes(expected):
    deadline = time.monotonic() + 240
    while time.monotonic() < deadline:
        node = admin('GET', '/api/admin/node')
        loading = 'LOADING' in str((admin('GET', '/api/admin/models').get('task') or {}).get('state', ''))
        lanes = node.get('parallelLanes') or 0
        if not loading and (lanes == expected or (expected == 1 and lanes in (0, 1))):
            return node
        time.sleep(2)
    raise RuntimeError(f'Parallel lanes did not reach {expected}: {node.get("parallelReason")}')


def https(secret, path, payload=None):
    request = urllib.request.Request(f'https://127.0.0.1:{LOCAL_PORT}{path}', data=payload, method='POST' if payload else 'GET',
                                     headers={'Authorization': f'Bearer {secret}', 'Content-Type': 'application/json',
                                              'Host': node_host})  # the node only accepts its own LAN host name
    context = ssl.create_default_context()
    context.check_hostname, context.verify_mode = False, ssl.CERT_NONE  # loopback via adb forward, self-signed node cert
    try:
        with urllib.request.urlopen(request, context=context, timeout=900) as response:
            return json.loads(response.read())
    except urllib.error.HTTPError as error:
        raise RuntimeError(f'{error.code}: {error.read()[:400]!r}') from None


def completion(secret, prompt):
    body = json.dumps({'model': model_id, 'messages': [{'role': 'user', 'content': prompt}],
                       'max_tokens': args.tokens, 'temperature': 0}).encode()
    start = time.monotonic()
    data = https(secret, '/v1/chat/completions', body)
    return {'seconds': time.monotonic() - start, 'completion': data['usage']['completion_tokens'],
            'prompt': data['usage']['prompt_tokens'], 'finish': data['choices'][0]['finish_reason']}


LOCAL_PORT = 18431  # host side of the adb forward; the phone keeps its own port
report = {'tokens': args.tokens, 'runs': []}
original = key_id = None
try:
    node = admin('GET', '/api/admin/node')
    original = node.get('parallelRequests') or 1
    node_port = node.get('listeningPort') or node.get('port') or 8080
    node_host = next(iter(u.split('//', 1)[1] for u in node.get('urls') or []), f'127.0.0.1:{node_port}')
    subprocess.run(adb + ['forward', f'tcp:{LOCAL_PORT}', f'tcp:{node_port}'], check=True, capture_output=True)
    key = admin('POST', '/api/admin/clients', {'userId': f'parallel-bench-{int(time.time())}', 'priority': 'NORMAL', 'maximumTokens': 2048,
                                               'dailyTokenLimit': 1_000_000, 'expiresAt': int(time.time() * 1000) + 3_600_000})
    key_id = key['id']
    model_id = None
    report['model'] = model_id
    model_id = https(key['secret'], '/v1/models')['data'][0]['id']
    report['model'] = model_id
    for lanes in [int(v) for v in args.lanes.split(',')]:
        admin('PUT', '/api/admin/parallel', {'parallelRequests': lanes})
        state = wait_lanes(lanes)
        completion(key['secret'], 'Say OK.')  # warm-up
        with concurrent.futures.ThreadPoolExecutor(lanes) as pool:
            start = time.monotonic()
            results = list(pool.map(lambda p: completion(key['secret'], p), PROMPTS[:lanes]))
            wall = time.monotonic() - start
        tokens = sum(r['completion'] for r in results)
        stats = admin('GET', '/api/admin/node')
        run = {'lanes': lanes, 'reportedLanes': state.get('parallelLanes'), 'reason': state.get('parallelReason'),
               'wallSeconds': round(wall, 2), 'completionTokens': tokens, 'aggregateTokensPerSecond': round(tokens / wall, 2),
               'requests': results, 'nodeSnapshot': {k: v for k, v in stats.items() if k.startswith('parallel')}}
        report['runs'].append(run)
        print(json.dumps({k: run[k] for k in ['lanes', 'reportedLanes', 'wallSeconds', 'completionTokens',
                                               'aggregateTokensPerSecond']}), flush=True)
finally:
    try:
        if original is not None:
            admin('PUT', '/api/admin/parallel', {'parallelRequests': original})
            report['restoredParallelRequests'] = original
    except RuntimeError as error:
        report['restoreError'] = str(error)
    if key_id:
        admin('DELETE', f'/api/admin/clients/{key_id}')
        admin('POST', f'/api/admin/clients/{key_id}/forget', {'purgeData': True})
        report['fixtureKeyRemoved'] = key_id not in [c['id'] for c in admin('GET', '/api/admin/clients')['clients']]
    page.close()
    write_json_atomic(args.report, report)
