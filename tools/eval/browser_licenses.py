"""Check public license delivery through the actual client browser and phone listener."""
import json
from urllib.parse import quote
from bidi import BrowserProtocol


def check(url, root):
    files = sorted((root / 'web/licenses').glob('*.txt'))
    protocol = BrowserProtocol(url)
    try:
        paths = ['/licenses/' + quote(path.name, safe='') for path in files]
        script = """(async()=>JSON.stringify(await Promise.all(PATHS.map(async path=>{
            const response=await fetch(path);
            return {status:response.status,type:response.headers.get('Content-Type'),
                nosniff:response.headers.get('X-Content-Type-Options'),body:await response.text()};
        }))))()""".replace('PATHS', json.dumps(paths))
        rows = json.loads(protocol.evaluate(script))
        assert len(rows) == len(files) and files
        for path, row in zip(files, rows):
            assert row['status'] == 200 and row['body'].encode('utf-8') == path.read_bytes(), (path.name, row['status'])
            assert row['type'].startswith('text/plain') and row['nosniff'] == 'nosniff', path.name
        return {'passed': True, 'textAssets': len(files), 'exactUtf8Bytes': True, 'plainTextAndNosniff': True}
    finally:
        protocol.close()
