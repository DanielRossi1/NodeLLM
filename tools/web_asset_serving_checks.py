"""Static host check: every module the web UI imports is served on the paths the phone WebView and the LAN server use.

a preview button did nothing on the phone. Each import of web/*.js must map to a route in WebAssets (or MathAssets),
and the sandbox frame path used by html-preview.js must be served with the sandbox headers.
"""
from pathlib import Path
import re
import sys

root = Path(__file__).resolve().parent.parent
web = root / 'web'
gateway = root / 'gateway/src/main/kotlin/nodellm/gateway'
assets = (gateway / 'WebAssets.kt').read_text(encoding='utf8')
math = (gateway / 'MathAssets.kt').read_text(encoding='utf8')
sandbox = (gateway / 'SandboxAssets.kt').read_text(encoding='utf8')

served_files = set(re.findall(r'"/[^"]+" to "([^"]+)"', assets))
served_paths = set(re.findall(r'"(/[^"]+)" to "', assets))
math_names = re.search(r'listOf\((.*?)\)', math, re.S).group(1)
served_files |= set(re.findall(r'"([^"]+)"', math_names))
served_paths |= {'/' + name for name in re.findall(r'"([^"]+)"', math_names)}
sandbox_path = re.search(r'const val path = "([^"]+)"', sandbox).group(1)

failures = []
imports = re.compile(r"""(?:import|export)\s[^'"]*?from\s*['"]\./([^'"]+)['"]|import\s*\(\s*['"]\./([^'"]+)['"]|^import\s*['"]\./([^'"]+)['"]""", re.M)
for module in sorted(web.glob('*.js')):
    for match in imports.finditer(module.read_text(encoding='utf8')):
        target = next(group for group in match.groups() if group)
        if target not in served_files:
            failures.append(f'{module.name} imports ./{target}, which WebAssets/MathAssets does not serve')

for module in sorted(web.glob('*.js')):
    for path in re.findall(r"""['"](/[a-z0-9_./-]+\.(?:html|js|css))['"]""", module.read_text(encoding='utf8')):
        if path not in served_paths:
            failures.append(f'{module.name} uses {path}, which is not a served route')

if sandbox_path not in served_paths:
    failures.append(f'SandboxAssets.path {sandbox_path} is not in WebAssets.files')
if 'sandbox-frame.html' not in served_files:
    failures.append('sandbox-frame.html must be served from web/')
if 'sandbox allow-scripts' not in sandbox:
    failures.append('the sandbox frame must carry the sandbox CSP directive')

if failures:
    print('\n'.join(failures))
    sys.exit(1)
print(f'Web asset serving checks passed: {len(served_files)} served files cover every import of web/*.js and the sandbox frame')
