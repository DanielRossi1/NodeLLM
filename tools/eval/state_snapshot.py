"""Owner-visible state of the phone master: profile, active model, presets, projects and chats (ids/titles/versions).
Used before and after installs to prove nothing of the user's changed. Prints JSON."""
import json, sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent))
from cdp import Page
p = Page([str(Path(__file__).resolve().parents[2] / '.tools/android-sdk/platform-tools/adb')], 'nodellm.android', 9363)
n = "import('https://nodellm.local/native.js').then(n=>n.request('GET',%s,'',30000)).then(r=>JSON.parse(r.body))"
get = lambda path: p.evaluate(n % json.dumps(path))
library = get('/api/admin/models')
state = {'profile': get('/api/profile'), 'active': library['active'],
         'presets': {m['id']: get(f"/api/admin/models/{m['id']}/preset") for m in library['models']},
         'projects': sorted((x['id'], x['title'], [(f['path'], f['version']) for f in x['files']]) for x in get('/api/projects')['projects']),
         'chats': sorted((c['id'], c.get('title'), c.get('version')) for c in get('/api/chats')['chats'])}
print(json.dumps(state, sort_keys=True, ensure_ascii=False)); p.close()
