"""Static site for the HTML preview browser check: serves web/ with the gateway's own Content-Security-Policy strings."""
from pathlib import Path
import http.server
import re
import socket
import ssl
import threading

GATEWAY = Path(__file__).resolve().parents[1] / 'gateway/src/main/kotlin/nodellm/gateway'


def policy_after(source: str, key: str) -> str:
    """The Content-Security-Policy string literals that follow `key`, joined as Kotlin concatenates them."""
    start = source.index(key)
    segment = source[start:source.index(')', start)]
    return ''.join(re.findall(r'"((?:[^"\\]|\\.)*)"', segment)[1:])


def gateway_policies() -> tuple[str, str]:
    sandbox = (GATEWAY / 'SandboxAssets.kt').read_text(encoding='utf8')
    assets = (GATEWAY / 'WebAssets.kt').read_text(encoding='utf8')
    return policy_after(sandbox, '"Content-Security-Policy" to'), policy_after(assets, '"Content-Security-Policy" to')


def serve(site: Path, sandbox_policy: str, page_policy: str, tls: ssl.SSLContext | None = None) -> http.server.ThreadingHTTPServer:
    class Handler(http.server.SimpleHTTPRequestHandler):
        def __init__(self, *args, **kwargs):
            super().__init__(*args, directory=str(site), **kwargs)

        def end_headers(self):
            policy = sandbox_policy if self.path.split('?')[0] == '/sandbox-frame.html' else page_policy
            self.send_header('Content-Security-Policy', policy)
            self.send_header('X-Content-Type-Options', 'nosniff')
            self.send_header('Referrer-Policy', 'no-referrer')
            self.send_header('Cache-Control', 'no-store')
            super().end_headers()

        def log_message(self, *args):
            pass

    with socket.socket() as probe:
        probe.bind(('127.0.0.1', 0))
        port = probe.getsockname()[1]
    server = http.server.ThreadingHTTPServer(('127.0.0.1', port), Handler)
    if tls is not None:
        server.socket = tls.wrap_socket(server.socket, server_side=True)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return server
