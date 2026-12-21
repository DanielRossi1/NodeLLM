"""Real Firefox check (headless, repository geckodriver): the HTML preview starts and its sandboxed page receives the source.

Serves web/ with the same Content-Security-Policy strings the gateway sends (read from WebAssets.kt and SandboxAssets.kt),
so the check runs the production policy, not a relaxed copy. "Run preview" stayed "Preview is stopped." on the phone.
"""
from pathlib import Path
import json
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

sys.path.insert(0, str(Path(__file__).resolve().parent))
from html_preview_serve import gateway_policies, serve  # noqa: E402
from host_toolchain import ToolchainError, firefox_path, geckodriver_path  # noqa: E402

ROOT = Path(__file__).resolve().parent.parent


class Session:
    def __init__(self, port: int, driver: Path, prefs: dict | None = None, accept_insecure_certs: bool = False):
        self.base = f'http://127.0.0.1:{port}'
        self.process = subprocess.Popen([str(driver), '--host', '127.0.0.1', '--port', str(port), '--log', 'fatal'],
                                        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        deadline = time.monotonic() + 15
        while True:
            try:
                self.request('GET', '/status')
                break
            except OSError:
                assert time.monotonic() < deadline, 'geckodriver did not start'
                time.sleep(.2)
        options = {'args': ['-headless'], 'prefs': prefs or {}}
        always = {'browserName': 'firefox', 'moz:firefoxOptions': options, 'acceptInsecureCerts': accept_insecure_certs}
        capabilities = {'capabilities': {'alwaysMatch': always}}
        self.sid = self.request('POST', '/session', capabilities)['sessionId']

    def request(self, method, path, body=None):
        data = None if body is None else json.dumps(body).encode()
        query = urllib.request.Request(self.base + path, data=data, method=method, headers={'Content-Type': 'application/json'})
        try:
            with urllib.request.urlopen(query, timeout=60) as reply:
                return json.load(reply)['value']
        except urllib.error.HTTPError as error:
            raise RuntimeError(json.load(error).get('value', {}).get('message', 'WebDriver error')) from error

    def script(self, source, *args):
        return self.request('POST', f'/session/{self.sid}/execute/sync', {'script': source, 'args': list(args)})

    def close(self):
        try:
            self.request('DELETE', f'/session/{self.sid}')
        finally:
            self.process.terminate()


def wait_for(session: Session, source: str, seconds: float = 60, accept=lambda value: value or None):
    """Polls `source` until `accept` returns a truthy result. The failure names the last value the page reported."""
    deadline = time.monotonic() + seconds
    while True:
        value = session.script(source)
        found = accept(value)
        if found:
            return found
        assert time.monotonic() < deadline, f'timed out after {seconds:g} s waiting for: {source}; last observed: {value!r}'
        time.sleep(.2)


def make_site(root: Path, with_frame: bool, source: str = '<p>Hi</p><button>Clicca</button>') -> Path:
    site = Path(tempfile.mkdtemp(prefix='html-preview-', dir=ROOT / 'build/tmp'))
    (site / 'web').symlink_to(ROOT / 'web', target_is_directory=True)
    if with_frame:
        (site / 'sandbox-frame.html').symlink_to(ROOT / 'web/sandbox-frame.html')
    (site / 'index.html').write_text('<!doctype html><html lang="en"><head><meta charset="utf-8"><title>Preview check</title></head>'
                                     '<body><div id="chat"></div><script type="module" src="app.js"></script></body></html>', encoding='utf8')
    (site / 'app.js').write_text("import {render} from './web/message-markdown.js';\nrender(document.getElementById('chat'), "
                                 + json.dumps('```html\n' + source + '\n```') + ");\n", encoding='utf8')
    return site


# The status text is transient: "Preview running" is replaced as soon as the sandboxed page navigates. A poll can miss it,
# so the page records every text the status node shows, from before Run is clicked until the check ends.
WATCH_STATUS = """
const status = document.querySelector('.html-preview [role=status]');
if (!status) return false;
window.__previewStatusObserver?.disconnect();
const seen = window.__previewStatusSeen = [status.textContent];
window.__previewStatusObserver = new MutationObserver(() => seen.push(status.textContent));
window.__previewStatusObserver.observe(status, {childList: true, characterData: true, subtree: true});
return true;
"""


def run_preview(session: Session):
    assert session.script(WATCH_STATUS) is True, 'the preview status node is missing before Run'
    button = session.request('POST', f'/session/{session.sid}/element', {'using': 'css selector', 'value': '.html-preview button'})
    session.request('POST', f'/session/{session.sid}/element/{list(button.values())[0]}/click', {})


def note_when(session: Session, prefix: str) -> str:
    """The first status text that starts with `prefix` since Run was clicked, including texts shown only briefly."""
    return wait_for(session, 'return window.__previewStatusSeen || null', accept=lambda seen: next((text for text in seen or [] if text.startswith(prefix)), None))


def main() -> int:
    try:
        driver = geckodriver_path()
        firefox_path()
    except ToolchainError as error:
        print(f'HTML preview browser checks: {error}', file=sys.stderr)
        return 1
    sandbox_policy, page_policy = gateway_policies()
    assert "sandbox allow-scripts" in sandbox_policy and "script-src 'self'" in page_policy, 'policies not read from the gateway'
    good = make_site(ROOT, with_frame=True)
    missing = make_site(ROOT, with_frame=False)
    evil = make_site(ROOT, True, "<p>Hi</p><script>location.href='/evil-redirected'</script>")
    servers = [serve(good, sandbox_policy, page_policy), serve(missing, sandbox_policy, page_policy), serve(evil, sandbox_policy, page_policy)]
    with socket.socket() as probe:
        probe.bind(('127.0.0.1', 0))
        driver_port = probe.getsockname()[1]
    session = Session(driver_port, driver)
    try:
        # The frame is served and runs: the source reaches the sandboxed page only after its ready message.
        session.request('POST', f'/session/{session.sid}/url', {'url': f'http://127.0.0.1:{servers[0].server_address[1]}/index.html'})
        wait_for(session, "return !!document.querySelector('.html-preview button')")
        run_preview(session)
        assert 'Stop it' in note_when(session, 'Preview running'), 'the preview did not report running'
        frame = session.request('POST', f'/session/{session.sid}/element', {'using': 'css selector', 'value': '.html-preview iframe'})
        session.request('POST', f'/session/{session.sid}/frame', {'id': {'element-6066-11e4-a52e-4f735466cecf': list(frame.values())[0]}})
        wait_for(session, "return !!document.querySelector('#preview p')")
        assert session.script("return document.querySelector('#preview p').textContent") == 'Hi', 'the sandboxed page did not receive the source'
        # alert shows an inline banner with the text as text; confirm and prompt return without a modal.
        assert session.script("window.alert('Saved <b>now</b>'); return document.querySelector('[role=alert] span').textContent") == 'Message from the page: Saved <b>now</b>', 'alert did not show an inline banner'
        assert session.script("return window.confirm('Sure?') === false && window.prompt('Name?') === null && document.querySelectorAll('[role=alert]').length === 3 && !document.querySelector('[role=alert] b')") is True, 'confirm or prompt did not answer inside the frame'
        session.request('POST', f'/session/{session.sid}/frame', {'id': None})
        # Script-driven navigation of the frame itself must stop the preview, not replace its contents.
        session.request('POST', f'/session/{session.sid}/url', {'url': f'http://127.0.0.1:{servers[2].server_address[1]}/index.html'})
        wait_for(session, "return !!document.querySelector('.html-preview button')")
        run_preview(session)
        note_when(session, 'Preview running')
        wait_for(session, "return !document.querySelector('.html-preview iframe')")
        assert 'navigate away' in session.script("return document.querySelector('.html-preview [role=status]').textContent"), 'script navigation must stop the preview'
        # Without the frame route the preview must say it did not start, never "running".
        session.request('POST', f'/session/{session.sid}/url', {'url': f'http://127.0.0.1:{servers[1].server_address[1]}/index.html'})
        wait_for(session, "return !!document.querySelector('.html-preview button')")
        run_preview(session)
        assert 'did not start' in note_when(session, 'Preview did not start'), 'a missing frame must not show running'
    finally:
        session.close()
        for server in servers:
            server.shutdown()
        for site in (good, missing, evil):
            shutil.rmtree(site, ignore_errors=True)
    print('HTML preview browser checks passed: Run preview reaches the sandboxed page under the gateway policy; a missing frame reports that it did not start')
    return 0


if __name__ == '__main__':
    sys.exit(main())
