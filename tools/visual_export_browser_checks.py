"""Real Firefox check (headless, repository geckodriver): every drawn chart and diagram exports a PNG and an SVG under the gateway policy.

The page loads the app's own stylesheets and the production modules (web/message-markdown.js, web/visual-export.js) and draws
bar, line, pie and diagram blocks in the midnight (dark) and sand (light) themes. PNG and SVG must decode, match in size
(PNG at 2x), contain visible ink, and the SVG must carry no external references or scripts.
"""
from pathlib import Path
import json
import re
import shutil
import socket
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from html_preview_serve import gateway_policies, serve  # noqa: E402
from html_preview_browser_checks import Session, wait_for  # noqa: E402
from host_toolchain import ToolchainError, firefox_path, geckodriver_path  # noqa: E402

ROOT = Path(__file__).resolve().parent.parent
WEB = ROOT / 'web'
BAR = {'type': 'bar', 'title': 'Vendite <b>2026</b>', 'x': ['Q1', 'Q2', 'Q3'], 'unit': 'k€',
       'series': [{'name': '2025', 'values': [12, 18, None]}, {'name': '2026', 'values': [15, -3, 14]}]}
LINE = {'type': 'line', 'x': ['Gen', 'Feb', 'Mar', 'Apr'], 'series': [{'name': 'Temp', 'values': [3, None, 9, 7]}]}
PIE = {'type': 'pie', 'title': 'Quote', 'x': ['A', 'B', 'C'], 'series': [{'name': 'Share', 'values': [3, 1, 2]}]}
FLOW = {'title': 'Ordine', 'nodes': [{'id': 'start', 'label': 'Ordine ricevuto', 'shape': 'round'}, {'id': 'paid', 'label': 'Pagato?', 'shape': 'diamond'},
        {'id': 'ship', 'label': 'Spedizione'}, {'id': 'remind', 'label': 'Sollecito'}],
        'edges': [{'from': 'start', 'to': 'paid'}, {'from': 'paid', 'to': 'ship', 'label': 'sì'}, {'from': 'paid', 'to': 'remind', 'label': 'no'}]}
CASES = {'bar': f'```chart\n{json.dumps(BAR, ensure_ascii=False)}\n```', 'line': f'```chart\n{json.dumps(LINE)}\n```',
         'pie': f'```chart\n{json.dumps(PIE)}\n```', 'diagram': f'```diagram\n{json.dumps(FLOW, ensure_ascii=False)}\n```'}
THEMES = ('midnight', 'sand')
EXTERNAL = re.compile(r'<script|foreignObject|href=|xlink|<image|https?://(?!www\.w3\.org/2000/svg)|url\((?!#)|var\(|style=', re.IGNORECASE)

PAGE_SCRIPT = """
import { render } from './message-markdown.js';
import { pngBlob, vectorSvg } from './visual-export.js';
// Counts pixels that differ from the corner (the figure background): visible ink, not a blank or cropped frame.
function ink(bitmap) {
  const canvas = document.createElement('canvas'); canvas.width = bitmap.width; canvas.height = bitmap.height;
  const context = canvas.getContext('2d'); context.drawImage(bitmap, 0, 0);
  const data = context.getImageData(0, 0, canvas.width, canvas.height).data, [r, g, b] = data;
  let differing = 0;
  for (let i = 0; i < data.length; i += 4) if (Math.abs(data[i] - r) + Math.abs(data[i + 1] - g) + Math.abs(data[i + 2] - b) > 60) differing++;
  return differing / (canvas.width * canvas.height);
}
window.exportCase = async (markdown, theme) => {
  document.documentElement.dataset.theme = theme;
  const root = document.getElementById('root'); root.replaceChildren(); render(root, markdown);
  const figure = root.querySelector('figure');
  const png = await pngBlob(figure), pngBitmap = await createImageBitmap(png);
  const svg = await vectorSvg(figure), text = await svg.text(), image = new Image();
  const url = URL.createObjectURL(svg); image.src = url;
  try { await image.decode(); } finally { URL.revokeObjectURL(url); }
  const bitmap = await createImageBitmap(image);
  return { text, png: { type: png.type, width: pngBitmap.width, height: pngBitmap.height, ink: ink(pngBitmap) },
    svg: { type: svg.type, width: image.naturalWidth, height: image.naturalHeight, ink: ink(bitmap) } };
};
window.menuLabels = markdown => {
  const root = document.getElementById('root'); root.replaceChildren(); render(root, markdown);
  return [...root.querySelectorAll('.export-actions option')].map(option => option.textContent);
};
"""


def make_site(page_script: str) -> Path:
    """Serves the app's own web/ files (symlinked, so the modules and stylesheets are the production ones) plus the check page."""
    site = Path(tempfile.mkdtemp(prefix='visual-export-'))
    for entry in WEB.iterdir():
        (site / entry.name).symlink_to(entry)
    index = (WEB / 'index.html').read_text(encoding='utf8')
    styles = ''.join(f'<link rel="stylesheet" href="{href}">' for href in re.findall(r'<link rel="stylesheet" href="(/[^"]+\.css)"', index))
    # The gateway's script-src 'self' forbids inline scripts, so the check script is a served file, as in the app.
    (site / 'visual-export-check.js').write_text(page_script, encoding='utf8')
    (site / 'visual-export-check.html').write_text(
        f'<!doctype html><html><head><meta charset="utf-8">{styles}</head><body><div id="root"></div>'
        '<script type="module" src="/visual-export-check.js"></script></body></html>', encoding='utf8')
    return site


def export_case(session: Session, markdown: str, theme: str) -> dict:
    """Runs the async page function through WebDriver's async script channel (the sync channel would not await promises)."""
    script = 'const done = arguments[arguments.length - 1]; window.exportCase(arguments[0], arguments[1]).then(done, error => done({ error: String(error) }));'
    result = session.request('POST', f'/session/{session.sid}/execute/async', {'script': script, 'args': [markdown, theme]})
    assert 'error' not in result, f'export failed: {result.get("error")}'
    return result


def check_case(session: Session, name: str, markdown: str, theme: str) -> None:
    result = export_case(session, markdown, theme)
    label = f'{name}/{theme}'
    png, svg = result['png'], result['svg']
    assert png['type'] == 'image/png' and png['width'] > 0 and png['height'] > 0, f'{label}: PNG is empty'
    assert png['width'] == 2 * svg['width'] and png['height'] == 2 * svg['height'], f'{label}: PNG is {png["width"]}x{png["height"]}, SVG is {svg["width"]}x{svg["height"]}'
    assert png['ink'] > 0.003, f'{label}: PNG looks blank ({png["ink"]:.4f} of pixels differ from the background)'
    assert svg['type'] == 'image/svg+xml' and svg['width'] > 0 and svg['height'] > 0, f'{label}: SVG did not decode'
    assert svg['ink'] > 0.003, f'{label}: SVG looks blank ({svg["ink"]:.4f} of pixels differ from the background)'
    assert not EXTERNAL.search(result['text'].replace('http://www.w3.org/2000/svg', '')), f'{label}: SVG has scripts, styles, variables or external references'
    print(f'{label}: PNG {png["width"]}x{png["height"]} ink {png["ink"]:.3f}; SVG {svg["width"]}x{svg["height"]} ink {svg["ink"]:.3f}')


def main() -> int:
    try:
        driver = geckodriver_path()
        firefox_path()
    except ToolchainError as error:
        print(f'Visual export browser checks: {error}', file=sys.stderr)
        return 1
    sandbox_policy, page_policy = gateway_policies()
    site = make_site(PAGE_SCRIPT)
    server = serve(site, sandbox_policy, page_policy)
    with socket.socket() as probe:
        probe.bind(('127.0.0.1', 0))
        driver_port = probe.getsockname()[1]
    session = Session(driver_port, driver)
    try:
        session.request('POST', f'/session/{session.sid}/url', {'url': f'http://127.0.0.1:{server.server_address[1]}/visual-export-check.html'})
        wait_for(session, 'return typeof window.exportCase === "function"')
        for theme in THEMES:
            for name, markdown in CASES.items():
                check_case(session, name, markdown, theme)
        expected = ['Image (PNG) · static picture', 'Vector (SVG) · static picture', 'Source (JSON) · editable source']
        for name, markdown in CASES.items():
            labels = session.request('POST', f'/session/{session.sid}/execute/sync', {'script': 'return window.menuLabels(arguments[0]);', 'args': [markdown]})
            assert labels == expected, f'{name}: menu offers {labels}'
    finally:
        session.close()
        server.shutdown()
        shutil.rmtree(site, ignore_errors=True)
    print('Visual export browser checks passed: PNG and SVG for bar, line, pie and diagram in dark and light themes, sizes consistent, ink visible, SVG self-contained')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
