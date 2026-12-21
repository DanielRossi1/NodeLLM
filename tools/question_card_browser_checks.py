"""Real Firefox (headless) check of the user question card on a 412x915 phone viewport.

The real web/ app is served over HTTPS under the native origin https://nodellm.local (reached through a local
CONNECT proxy, because the origin is fixed and binding port 443 is not allowed here). A fake native port, handed to
the page the way the Android app does it, answers the API calls. While a question waits, the card must not block the
header, drawer, tabs, New chat or the conversation: the hamburger is hit-tested with elementFromPoint and clicked
with a real pointer action at its coordinates.
"""
from pathlib import Path
import base64
import json
import shutil
import socket
import ssl
import subprocess
import sys
import tempfile
import threading
import time

sys.path.insert(0, str(Path(__file__).resolve().parent))
from html_preview_browser_checks import Session, wait_for  # noqa: E402
from html_preview_serve import gateway_policies, serve  # noqa: E402
from host_toolchain import ToolchainError, firefox_path, geckodriver_path  # noqa: E402

ROOT = Path(__file__).resolve().parent.parent
ORIGIN_HOST = 'nodellm.local'
VIEWPORT = (412, 915)
REPORT_DIR = ROOT / 'build/question-card-browser'

# The fake native port: the same JSON request/response contract the Android bridge uses (web/native.js).
FAKE_NATIVE = r"""
(() => {
  const calls = window.__nodellmCalls = [];
  const answers = window.__nodellmAnswers = [];
  const runs = {}, tools = {}, chats = {};
  let runSequence = 0, chatSequence = 0;
  const reply = (status, body) => ({status, body: JSON.stringify(body)});
  const runOf = id => ({id, state: runs[id].state, activeTool: runs[id].activeTool, output: runs[id].output || '', reasoning: [], events: [], outcome: runs[id].state === 'COMPLETED' ? {reason: 'STOP'} : null});
  const startRun = () => {
    const number = ++runSequence, id = `run-${number}`, tool = `q-${number}`;
    runs[id] = {state: 'WAITING_USER', activeTool: tool, output: ''};
    tools[tool] = {id: tool, tool: 'user.ask', state: 'WAITING_INPUT', arguments: {question: `Question ${number}: which style?`, choices: '["Short","Detailed","Example"]'}, runId: id};
    return id;
  };
  const finish = tool => { const entry = tools[tool]; entry.state = 'COMPLETED'; runs[entry.runId].state = 'COMPLETED'; runs[entry.runId].output = 'Done'; };
  const route = (method, path, body) => {
    if (method === 'GET' && path === '/api/session') return reply(200, {userId: 'synthetic', nativeMasterAccess: true});
    if (method === 'GET' && path === '/api/profile') return reply(200, {historyEnabled: true, historyKind: 'all', thinkingEffort: 'low', rollingContext: true});
    if (method === 'PATCH' && path === '/api/profile') return reply(200, {});
    if (method === 'GET' && path === '/api/chats') return reply(200, {chats: Object.values(chats).map(c => ({id: c.id, title: c.title, updatedAt: c.updatedAt, version: c.version, messageCount: c.messages.length}))});
    if (method === 'GET' && path === '/api/tools') return reply(200, {tools: ['user.ask', 'web.search', 'code.run'].map(id => ({id, name: id, available: true}))});
    if (method === 'GET' && path === '/api/capabilities') return reply(200, {models: [{id: 'check-model', name: 'Check model', tools: true, prefilledReasoning: false, toolProtocol: 'native'}], documentInput: false, imageInput: false});
    if (method === 'GET' && path === '/api/projects') return reply(200, {projects: []});
    if (method === 'POST' && path === '/api/chats') { const id = `chat-${++chatSequence}`; chats[id] = {id, title: body.title || 'Chat', messages: body.messages || [], version: 1, updatedAt: Date.now()}; return reply(200, {id, version: 1}); }
    let match = /^\/api\/chats\/([^/]+)$/.exec(path);
    if (match && method === 'PUT') { const chat = chats[match[1]]; chat.messages = body.messages; chat.title = body.title || chat.title; chat.version += 1; return reply(200, {id: chat.id, version: chat.version}); }
    if (match && method === 'GET') { const chat = chats[match[1]]; return chat ? reply(200, {id: chat.id, title: chat.title, messages: chat.messages, version: chat.version}) : reply(404, {code: 'NOT_FOUND', message: 'No chat'}); }
    match = /^\/api\/chats\/([^/]+)\/branches$/.exec(path);
    if (match && method === 'GET') return reply(200, {branches: []});
    if (method === 'POST' && path === '/api/conversations/runs') return reply(200, {id: startRun()});
    match = /^\/api\/conversations\/runs\/([^/]+)$/.exec(path);
    if (match && method === 'GET' && runs[match[1]]) return reply(200, runOf(match[1]));
    match = /^\/api\/admissions\/([^/]+)$/.exec(path);
    if (match && method === 'GET') { const id = `run-${runSequence}`; return reply(200, {endpoint: '/api/conversations/runs', state: 'ADMITTED', id}); }
    match = /^\/api\/tools\/runs\/([^/]+)$/.exec(path);
    if (match && method === 'GET' && tools[match[1]]) return reply(200, tools[match[1]]);
    match = /^\/api\/tools\/runs\/([^/]+)\/answer$/.exec(path);
    if (match && method === 'POST' && tools[match[1]]) { answers.push({tool: match[1], answer: body.answer}); finish(match[1]); return reply(200, {}); }
    match = /^\/api\/tools\/runs\/([^/]+)$/.exec(path);
    if (match && method === 'DELETE' && tools[match[1]]) { answers.push({tool: match[1], skipped: true}); finish(match[1]); return reply(200, {}); }
    return reply(404, {code: 'NOT_FOUND', message: `Not served by the check: ${method} ${path}`});
  };
  const channel = new MessageChannel();
  channel.port1.onmessage = event => {
    const message = JSON.parse(event.data);
    if (message.kind !== 'request') return;
    calls.push({method: message.method, path: message.path});
    let result;
    try { result = route(message.method, message.path, message.body ? JSON.parse(message.body) : {}); }
    catch (error) { result = reply(500, {code: 'CHECK', message: String(error)}); }
    channel.port1.postMessage(JSON.stringify({id: message.id, ...result}));
  };
  window.postMessage('nodellm:port', '*', [channel.port2]);
  return true;
})();
"""


def make_certificate(folder: Path) -> tuple[Path, Path]:
    certificate, key = folder / 'cert.pem', folder / 'key.pem'
    subprocess.run(['openssl', 'req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-days', '1', '-subj', f'/CN={ORIGIN_HOST}',
                    '-addext', f'subjectAltName=DNS:{ORIGIN_HOST}', '-keyout', str(key), '-out', str(certificate)],
                   check=True, capture_output=True)
    return certificate, key


def connect_proxy(tls_port: int) -> socket.socket:
    """Local HTTP proxy that tunnels CONNECT nodellm.local:443 to the TLS server and refuses everything else."""
    listener = socket.socket()
    listener.bind(('127.0.0.1', 0))
    listener.listen()

    def pipe(source: socket.socket, target: socket.socket):
        try:
            while data := source.recv(65536):
                target.sendall(data)
        except OSError:
            pass
        finally:
            for side in (source, target):
                try:
                    side.shutdown(socket.SHUT_RDWR)
                except OSError:
                    pass

    def handle(client: socket.socket):
        try:
            head = b''
            while b'\r\n\r\n' not in head:
                chunk = client.recv(1024)
                if not chunk:
                    return
                head += chunk
            request_line = head.split(b'\r\n', 1)[0].decode('latin-1')
            if request_line != f'CONNECT {ORIGIN_HOST}:443 HTTP/1.1':
                client.sendall(b'HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n')
                return
            upstream = socket.create_connection(('127.0.0.1', tls_port))
            client.sendall(b'HTTP/1.1 200 Connection established\r\n\r\n')
            threading.Thread(target=pipe, args=(upstream, client), daemon=True).start()
            pipe(client, upstream)
        except OSError:
            pass
        finally:
            client.close()

    def accept_loop():
        while True:
            try:
                connection, _ = listener.accept()
            except OSError:
                return
            threading.Thread(target=handle, args=(connection,), daemon=True).start()

    threading.Thread(target=accept_loop, daemon=True).start()
    return listener


def save_screenshot(session: Session, name: str):
    """PNG of the phone frame at this moment, kept with the run's evidence."""
    REPORT_DIR.mkdir(parents=True, exist_ok=True)
    (REPORT_DIR / name).write_bytes(base64.b64decode(session.request('GET', f'/session/{session.sid}/screenshot')))
    return REPORT_DIR / name


def pointer_click(session: Session, x: float, y: float):
    """A real pointer press and release at viewport coordinates (CSS pixels)."""
    session.request('POST', f'/session/{session.sid}/actions', {'actions': [{
        'type': 'pointer', 'id': 'mouse', 'parameters': {'pointerType': 'mouse'},
        'actions': [{'type': 'pointerMove', 'x': round(x), 'y': round(y), 'origin': 'viewport', 'duration': 0},
                    {'type': 'pointerDown', 'button': 0}, {'type': 'pointerUp', 'button': 0}]}]})
    session.request('DELETE', f'/session/{session.sid}/actions')


# Finds the element with the selector, checks that the hit test at its centre reaches it (or a descendant), then clicks there.
HIT_TEST = """
const target = document.querySelector(arguments[0]);
if (!target) return {found: false};
target.scrollIntoView({block: 'nearest'});
const rect = target.getBoundingClientRect();
const x = rect.left + rect.width / 2, y = rect.top + rect.height / 2;
const hit = document.elementFromPoint(x, y);
const describe = node => node ? `${node.tagName.toLowerCase()}${node.id ? '#' + node.id : ''}${node.className && typeof node.className === 'string' ? '.' + node.className.trim().split(/\\s+/).join('.') : ''}` : 'nothing';
return {found: true, x, y, reachable: !!hit && (target === hit || target.contains(hit)), hit: describe(hit), width: rect.width, height: rect.height};
"""


def hit_click(session: Session, selector: str):
    """Clicks the middle of the element with a real pointer action after checking the hit test reaches it."""
    probe = session.script(HIT_TEST, selector)
    assert probe['found'], f'{selector} is missing'
    assert probe['reachable'], f'{selector} is covered at its centre by {probe["hit"]}; a tap there does nothing'
    pointer_click(session, probe['x'], probe['y'])


def card_state(session: Session) -> dict:
    return session.script("""
const card = document.querySelector('dialog.user-question');
if (!card) return {present: false, open: false};
const rect = card.getBoundingClientRect(), composer = document.querySelector('#composer').getBoundingClientRect(),
  header = document.querySelector('.app-header').getBoundingClientRect();
return {present: true, open: card.open, modal: card.matches(':modal'), top: rect.top, bottom: rect.bottom, height: rect.height,
  composerTop: composer.top, headerBottom: header.bottom, viewportHeight: innerHeight};
""")


def send_message(session: Session, text: str):
    # Typing first: with an empty box the round button is the microphone; Send appears once there is text (and the previous turn is over).
    field = session.request('POST', f'/session/{session.sid}/element', {'using': 'css selector', 'value': '#prompt'})
    session.request('POST', f'/session/{session.sid}/element/{list(field.values())[0]}/value', {'text': text})
    wait_for(session, "const b = document.querySelector('#composer [type=submit]'); return !b.hidden && !b.disabled && b.getBoundingClientRect().width > 0 ? true : null")
    hit_click(session, '#composer [type=submit]')


def choose_tool(session: Session, tool: str):
    """Turns on one chat tool through the real + menu, as the person does; questions run only in tool conversations."""
    hit_click(session, '#composer-plus')
    wait_for(session, "return !document.querySelector('#composer-menu').hidden ? true : null")
    probe = session.script("""
const option = document.querySelector(`#composer-menu [data-tool="${arguments[0]}"]`);
if (!option) return null;
const target = option.closest('label') || option;
target.scrollIntoView({block: 'nearest'});
const rect = target.getBoundingClientRect(), x = rect.left + rect.width / 2, y = rect.top + rect.height / 2;
const hit = document.elementFromPoint(x, y);
return {x, y, reachable: !!hit && (target === hit || target.contains(hit))};
""", tool)
    assert probe and probe['reachable'], f'{tool} is not tappable in the + menu: {probe}'
    pointer_click(session, probe['x'], probe['y'])
    hit_click(session, '#composer-plus')
    wait_for(session, "return document.querySelector('#composer-menu').hidden ? true : null")


def click_text(session: Session, selector: str, text: str):
    """Real click on the first element matching `selector` whose text is `text`; its hit test must reach it."""
    probe = session.script("""
const target = [...document.querySelectorAll(arguments[0])].find(node => node.textContent.trim() === arguments[1]);
if (!target) return null;
target.scrollIntoView({block: 'nearest'});
const rect = target.getBoundingClientRect(), x = rect.left + rect.width / 2, y = rect.top + rect.height / 2;
const hit = document.elementFromPoint(x, y);
return {x, y, reachable: !!hit && (target === hit || target.contains(hit))};
""", selector, text)
    assert probe and probe['reachable'], f'"{text}" is not tappable through {selector}: {probe}'
    pointer_click(session, probe['x'], probe['y'])


HARNESS = """<!doctype html><html lang="en"><head><meta charset="utf-8"><title>Phone viewport</title>
<style>html,body{margin:0;overflow:hidden;background:#777}iframe{display:block;border:0}</style></head>
<body><iframe id="phone" src="/index.html" title="Phone" width="%d" height="%d"></iframe></body></html>""" % VIEWPORT

# The browser window cannot be narrower than about 500 CSS px, so the app is framed at the phone size. The gateway policy
# is kept as served except frame-ancestors, which would refuse this harness frame.
FRAME_FREE_ORIGIN = "frame-ancestors 'none'; "
FRAME_ELEMENT = 'element-6066-11e4-a52e-4f735466cecf'


def make_site(root: Path) -> Path:
    site = root / 'site'
    site.mkdir()
    for entry in (ROOT / 'web').iterdir():
        (site / entry.name).symlink_to(entry)
    (site / 'harness.html').write_text(HARNESS, encoding='utf8')
    return site


def main() -> int:
    try:
        driver = geckodriver_path()
        firefox_path()
    except ToolchainError as error:
        print(f'Question card browser check: {error}', file=sys.stderr)
        return 1
    sandbox_policy, page_policy = gateway_policies()
    assert FRAME_FREE_ORIGIN in page_policy, 'the gateway policy changed; update FRAME_FREE_ORIGIN'
    tmp = Path(tempfile.mkdtemp(prefix='question-card-', dir=ROOT / 'build/tmp'))
    certificate, key = make_certificate(tmp)
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(certificate, key)
    server = serve(make_site(tmp), sandbox_policy, page_policy.replace(FRAME_FREE_ORIGIN, ''), tls=context)
    proxy = connect_proxy(server.server_address[1])
    proxy_port = proxy.getsockname()[1]
    prefs = {'network.proxy.type': 1, 'network.proxy.http': '127.0.0.1', 'network.proxy.http_port': proxy_port,
             'network.proxy.ssl': '127.0.0.1', 'network.proxy.ssl_port': proxy_port, 'network.proxy.no_proxies_on': '',
             'browser.shell.checkDefaultBrowser': False}
    with socket.socket() as probe:
        probe.bind(('127.0.0.1', 0))
        driver_port = probe.getsockname()[1]
    session = Session(driver_port, driver, prefs=prefs, accept_insecure_certs=True)
    try:
        session.request('POST', f'/session/{session.sid}/window/rect', {'width': 600, 'height': 1200})
        session.request('POST', f'/session/{session.sid}/url', {'url': f'https://{ORIGIN_HOST}/harness.html'})
        wait_for(session, "return !!document.querySelector('#phone')")
        frame = session.request('POST', f'/session/{session.sid}/element', {'using': 'css selector', 'value': '#phone'})
        session.request('POST', f'/session/{session.sid}/frame', {'id': {FRAME_ELEMENT: list(frame.values())[0]}})
        wait_for(session, "return !!document.querySelector('#composer') && location.origin === 'https://nodellm.local'")
        assert session.script('return [innerWidth, innerHeight]') == list(VIEWPORT), 'the phone frame is not 412x915 CSS px'
        session.script(FAKE_NATIVE)
        wait_for(session, "return document.body.dataset.native === 'true'")
        run_checks(session)
    finally:
        session.close()
        server.shutdown()
        proxy.close()
        shutil.rmtree(tmp, ignore_errors=True)
    print('Question card browser checks passed')
    return 0


def run_checks(session: Session):
        choose_tool(session, 'web.search')
        send_message(session, 'First question please')
        wait_for(session, "return document.querySelector('dialog.user-question[open]') && document.querySelector('#user-question-title').textContent")
        save_screenshot(session, 'card-waiting.png')
        # The phone user taps the hamburger while the question waits: the drawer must open.
        hit_click(session, '#history-toggle')
        wait_for(session, "return document.querySelector('#history-drawer.open') ? true : null")
        wait_for(session, "const r = document.querySelector('#history-drawer').getBoundingClientRect(); return r.left >= 0 && r.width > 0 ? true : null")
        save_screenshot(session, 'drawer-while-question-waits.png')
        assert session.script("return document.querySelector('dialog.user-question')?.open") is True, 'the drawer must not dismiss the question'
        card = card_state(session)
        assert card['open'] and not card['modal'], f'the question must be a non-modal card: {card}'
        assert card['bottom'] <= card['composerTop'] and card['top'] >= card['headerBottom'], f'the card overlaps the header or composer: {card}'
        backdrop = session.script("const b = document.querySelector('#drawer-backdrop').getBoundingClientRect(); return [b.right - 8, b.bottom - 8]")
        pointer_click(session, *backdrop)
        wait_for(session, "return document.querySelector('#history-drawer.open') ? null : true")
        # The conversation can be read and its options work with a real click.
        click_text(session, '.user-question-options label span', 'Detailed')
        hit_click(session, '.user-question button.primary')
        wait_for(session, "return !document.querySelector('dialog.user-question[open]') ? true : null")
        assert session.script("return window.__nodellmAnswers.at(-1)") == {'tool': 'q-1', 'answer': 'Detailed'}, 'the chosen option was not sent'
        # Not now skips the question explicitly.
        send_message(session, 'Second question please')
        wait_for(session, "return document.querySelector('dialog.user-question[open]') ? true : null")
        click_text(session, '.user-question button', 'Not now')
        wait_for(session, "return !document.querySelector('dialog.user-question[open]') ? true : null")
        assert session.script("return window.__nodellmAnswers.at(-1)") == {'tool': 'q-2', 'skipped': True}, 'Not now did not skip'
        # Escape is the same explicit skip.
        send_message(session, 'Third question please')
        wait_for(session, "return document.querySelector('dialog.user-question[open]') ? true : null")
        session.request('POST', f'/session/{session.sid}/actions', {'actions': [{'type': 'key', 'id': 'keys', 'actions': [{'type': 'keyDown', 'value': '\ue00c'}, {'type': 'keyUp', 'value': '\ue00c'}]}]})
        session.request('DELETE', f'/session/{session.sid}/actions')
        wait_for(session, "return !document.querySelector('dialog.user-question[open]') ? true : null")
        assert session.script("return window.__nodellmAnswers.at(-1)") == {'tool': 'q-3', 'skipped': True}, 'Escape did not skip'
        # New chat hides a waiting card; returning to the chat shows it again.
        send_message(session, 'Fourth question please')
        wait_for(session, "return document.querySelector('dialog.user-question[open]') ? true : null")
        # New chat sits in the drawer: open it, then start a new chat. The waiting card belongs to the old chat.
        hit_click(session, '#history-toggle')
        wait_for(session, "return document.querySelector('#history-drawer.open') ? true : null")
        wait_for(session, "const r = document.querySelector('#new-chat').getBoundingClientRect(); return r.left >= 0 && r.right <= innerWidth ? true : null")
        hit_click(session, '#new-chat')
        wait_for(session, "return document.querySelector('dialog.user-question[open]') ? null : true")
        # The conversation (saved under its first question) is reopened from the drawer: its node run is reattached and the question shows again.
        hit_click(session, '#history-toggle')
        wait_for(session, "return document.querySelector('#history-drawer.open') ? true : null")
        wait_for(session, "return [...document.querySelectorAll('#history-list .history-entry')].some(node => node.textContent === 'First question please') ? true : null")
        click_text(session, '#history-list .history-entry', 'First question please')
        wait_for(session, "return document.querySelector('dialog.user-question[open]') ? true : null")
        assert session.script("return document.querySelector('#user-question-title').textContent") == 'Question 4: which style?', 'the reattached card shows another question'
        save_screenshot(session, 'card-reattached.png')


if __name__ == '__main__':
    sys.exit(main())
