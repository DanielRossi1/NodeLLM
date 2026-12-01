"""Read the native master's own saved chats for an explicitly requested diagnostic audit."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'tools/eval'))
from cdp import Page

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--output', type=Path, required=True)
args = parser.parse_args()
folder = args.output.resolve()
assert folder.is_relative_to(ROOT)
folder.mkdir(parents=True, exist_ok=True)
os.environ['TMPDIR'] = str(ROOT / 'build/tmp')
adb = [str(ROOT / '.tools/android-sdk/platform-tools/adb')]
devices = [line.split()[0] for line in subprocess.check_output(adb + ['devices'], text=True).splitlines()[1:]
           if len(line.split()) >= 2 and line.split()[1] == 'device']
assert len(devices) == 1, 'Connect one authorized phone'
page = Page(adb + ['-s', devices[0]], 'nodellm.android', 9361)
page.socket.settimeout(45)


def request(path):
    return page.evaluate('(async()=>{const a=await import("/api.js");return a.request(PATH);})()'.replace('PATH', json.dumps(path)))


def private(path, value):
    temporary = path.with_suffix('.partial')
    descriptor = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(descriptor, 'w') as output:
        json.dump(value, output, ensure_ascii=False)
        output.flush()
        os.fsync(output.fileno())
    temporary.replace(path)


try:
    assert page.evaluate("document.body.dataset.native==='true'")
    headers = request('/api/chats')['chats']
    summaries = []
    for header in headers:
        identifier = header['id']
        chat = request('/api/chats/' + identifier)
        messages = chat.get('messages', [])
        if chat.get('paged'):
            messages = []
            start = 0
            while True:
                rows = request(f'/api/chats/{identifier}/rows/{start}')
                assert rows['version'] == chat['version'], 'Chat changed during read; retry the diagnostic snapshot'
                messages.extend(rows['messages'])
                assert len(messages) <= 2048
                if 'next' not in rows:
                    break
                assert rows['next'] > start
                start = rows['next']
        chat['messages'] = messages
        private(folder / (identifier + '.json'), chat)
        outcomes = [{'index': index, 'finishReason': row.get('finishReason'), 'jobState': row.get('jobState'),
                     'contextWindow': row.get('contextWindow'), 'characters': len(row.get('text', '')),
                     'reasoningCharacters': len(row.get('reasoning', '')), 'complete': row.get('complete')}
                    for index, row in enumerate(messages) if row['type'] in ('assistant', 'error')]
        summaries.append({'id': identifier, 'messages': len(messages), 'outcomes': outcomes})
    private(folder / 'summary-private.json', summaries)
    print(json.dumps({'chatsRead': len(headers), 'messagesRead': sum(row['messages'] for row in summaries),
                      'lengthFinishes': sum(o['finishReason'] == 'LENGTH' for row in summaries for o in row['outcomes']),
                      'onlyNativeOwner': True, 'noWritesToPhone': True}))
finally:
    page.close()
