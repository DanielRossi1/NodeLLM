"""Host screenshots of the composer Skills picker and the Skills page, in light and dark, from the development workspace.

Start the workspace first (tools/run-host.sh); it writes build/dev-address and build/dev-user-key. Artifacts stay in build/.
"""
import argparse
import json
import shutil
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'tools/eval'))
from firefox import Firefox  # noqa: E402

VARIANTS = {'light': 0, 'dark': 1}
VIEWPORTS = {'phone': (390, 844), 'desktop': (1280, 800)}
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--out', type=Path, default=Path('build/x10/skills-ui/shots'))
args = parser.parse_args()
out = (ROOT / args.out).resolve()
assert out.is_relative_to(ROOT), 'Artifacts stay in the repository'
url = (ROOT / 'build/dev-address').read_text().strip()
key = (ROOT / 'build/dev-user-key').read_text().strip()
report = {'passed': False, 'variants': {}}
out.mkdir(parents=True, exist_ok=True)
try:
    for (name, dark), (viewport, (width, height)) in ((item, size) for item in VARIANTS.items() for size in VIEWPORTS.items()):
        run = f'{viewport}-{name}'
        folder = out / run
        if folder.exists():
            assert folder.is_relative_to(ROOT)
            shutil.rmtree(folder)
        # The one-time key travels in the fragment (never sent to the server); the sign-in form only pre-fills.
        browser = Firefox(folder, url + '#key=' + key, {'ui.systemUsesDarkTheme': dark})
        try:
            browser.request('POST', f'/session/{browser.session}/window/rect', {'width': width, 'height': height})
            browser.js("(()=>{document.querySelector('#login-form').requestSubmit();return true})()")
            browser.wait("!document.querySelector('#login-dialog').open", 60)
            # Opening the + menu loads the tool catalog; the Skills entry appears only when skills.read is offered.
            # The + button is wired when the tool controls bind; clicking before that does nothing.
            browser.wait("typeof document.querySelector('#composer-plus').onclick === 'function'", 60)
            browser.js("(()=>{document.querySelector('#composer-plus').click();return true})()")
            browser.wait("!document.querySelector('#composer-menu').hidden && !document.querySelector('#skill-picker-toggle').hidden", 60)
            # Skills in the + menu closes the menu and opens the sheet (a modal dialog, bottom sheet on phones).
            browser.js("(()=>{document.querySelector('#skill-picker-toggle').click();return true})()")
            browser.wait("document.querySelector('#skill-sheet').open && document.querySelectorAll('.skill-sheet-row').length > 0 && document.querySelector('#composer-menu').hidden", 20)
            shown = browser.js("(()=>({dark: matchMedia('(prefers-color-scheme: dark)').matches, options: [...document.querySelectorAll('.skill-sheet-text strong')].map(n => n.textContent)}))()")
            browser.js("(async()=>{await new Promise(done => setTimeout(done, 500));return true})()")  # the sheet slides up on phones
            browser.screenshot(f'{run}-composer-skills')
            browser.js("(()=>{document.querySelector('#skill-sheet-manage').click();return true})()")
            browser.wait("document.querySelectorAll('#skills-list .skill-item').length > 0", 60)
            library = browser.js("(()=>({items: [...document.querySelectorAll('#skills-list .skill-item h3')].map(n => n.textContent), title: document.querySelector('#page-title').textContent}))()")
            browser.screenshot(f'{run}-skills-page')
            report['variants'][run] = {'width': width, 'dark': shown['dark'], 'options': shown['options'], 'page': library}
        finally:
            browser.close()
    report['passed'] = all(item['options'] and item['page']['items'] for item in report['variants'].values())
finally:
    (out / 'report.json').write_text(json.dumps(report, indent=2, ensure_ascii=False) + '\n')
print(json.dumps(report, ensure_ascii=False))
if not report['passed']:
    raise SystemExit('Skills UI smoke failed')
