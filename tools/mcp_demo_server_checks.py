#!/usr/bin/env python3
"""Host self-check for tools/mcp_demo_server.py: real loopback sockets, ephemeral ports, stdlib client only.

Exit 0 when every flow passes; the first failing assertion exits 1 with its label. Run: python3 -I -B tools/mcp_demo_server_checks.py
"""
from __future__ import annotations

import http.client
import importlib.util
import json
import os
import re
import secrets
import shutil
import ssl
import subprocess
import sys
import tempfile
import threading
from pathlib import Path

SERVER_PATH = Path(__file__).resolve().parent / 'mcp_demo_server.py'
spec = importlib.util.spec_from_file_location('mcp_demo_server', SERVER_PATH)
demo = importlib.util.module_from_spec(spec)
spec.loader.exec_module(demo)

BEARER = secrets.token_urlsafe(12)  # generated per run: no token-shaped literal in the committed tree
PROTOCOL = demo.PROTOCOL_VERSION
TIME_PATTERN = re.compile(r'^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\+00:00$')


def require(condition: bool, label: str) -> None:
    if not condition:
        raise SystemExit(f'FAIL: {label}')
    print(f'ok: {label}')


class Client:
    """One HTTP connection per request, like the app's HttpURLConnection: no keep-alive assumptions."""

    def __init__(self, port: int, token: str | None = BEARER, context: ssl.SSLContext | None = None) -> None:
        self.port = port
        self.token = token
        self.context = context

    def request(self, method: str, body: bytes | None = None, headers: dict | None = None, path: str = '/mcp'):
        if self.context is None:
            connection = http.client.HTTPConnection('127.0.0.1', self.port, timeout=10)
        else:
            connection = http.client.HTTPSConnection('127.0.0.1', self.port, timeout=10, context=self.context)
        sent = {'Accept': 'application/json, text/event-stream', 'MCP-Protocol-Version': PROTOCOL}
        if body is not None:
            sent['Content-Type'] = 'application/json'
        if self.token is not None:
            sent['Authorization'] = f'Bearer {self.token}'
        sent.update(headers or {})
        connection.request(method, path, body=body, headers=sent)
        response = connection.getresponse()
        data = response.read()
        connection.close()
        return response.status, response, (json.loads(data) if data else None)

    def post(self, message: dict | None, session: str | None = None, headers: dict | None = None):
        extra = dict(headers or {})
        if session is not None:
            extra['Mcp-Session-Id'] = session
        body = None if message is None else json.dumps(message).encode()
        return self.request('POST', body, extra)


def start(context_args: tuple | None = None):
    server = demo.make_server('127.0.0.1', 0, BEARER, context_args)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return server


def flow_plain(port: int) -> None:
    client = Client(port)
    status, _, _ = Client(port, token=None).post({'jsonrpc': '2.0', 'id': 1, 'method': 'tools/list'})
    require(status == 401, 'POST without a token is refused with 401')
    status, response, _ = Client(port, token=BEARER + 'x').post({'jsonrpc': '2.0', 'id': 1, 'method': 'tools/list'})
    require(status == 401 and response.getheader('WWW-Authenticate') == 'Bearer', 'wrong token is refused with 401 and a Bearer challenge')

    status, response, reply = client.post({'jsonrpc': '2.0', 'id': 1, 'method': 'initialize', 'params': {
        'protocolVersion': PROTOCOL, 'capabilities': {}, 'clientInfo': {'name': 'check', 'version': '0'}}})
    session = response.getheader('Mcp-Session-Id')
    require(status == 200 and session and len(session) <= 256, 'initialize returns 200 and a session id')
    require(reply['result']['protocolVersion'] == PROTOCOL and reply['result']['serverInfo']['name'] == 'nodellm-demo',
            'initialize reports protocol 2025-06-18 and serverInfo nodellm-demo')

    status, _, body = client.post({'jsonrpc': '2.0', 'method': 'notifications/initialized'}, session=session)
    require(status == 202 and body is None, 'notifications/initialized returns 202 with no body')

    status, _, reply = client.post({'jsonrpc': '2.0', 'id': 2, 'method': 'tools/list'}, session=session)
    names = [tool['name'] for tool in reply['result']['tools']]
    require(status == 200 and names == ['add', 'word_count', 'utc_time'], 'tools/list offers add, word_count and utc_time')
    require(all(tool['inputSchema']['type'] == 'object' for tool in reply['result']['tools']), 'every tool has an object inputSchema')

    def call(request_id: int, name: str, arguments: dict) -> dict:
        _, _, body = client.post({'jsonrpc': '2.0', 'id': request_id, 'method': 'tools/call',
                                  'params': {'name': name, 'arguments': arguments}}, session=session)
        return body

    reply = call(3, 'add', {'a': 2, 'b': 3})
    require(reply['result'] == {'content': [{'type': 'text', 'text': '5'}], 'isError': False}, 'add 2 + 3 returns 5')
    require(call(4, 'add', {'a': 0.5, 'b': 0.25})['result']['content'][0]['text'] == '0.75', 'add accepts fractions')
    reply = call(5, 'add', {'a': 'two', 'b': 3})
    require(reply['result']['isError'] is True, 'add refuses a non-number as an isError result')
    reply = call(6, 'word_count', {'text': 'one two  three'})
    require(reply['result']['content'][0]['text'] == '3 words, 14 characters', 'word_count counts words and characters')
    reply = call(7, 'utc_time', {})
    require(TIME_PATTERN.match(reply['result']['content'][0]['text']) is not None, 'utc_time returns an ISO 8601 UTC timestamp')
    require(call(8, 'nope', {})['error']['code'] == -32602, 'an unknown tool is a JSON-RPC -32602 error')
    _, _, reply = client.post({'jsonrpc': '2.0', 'id': 9, 'method': 'ping'}, session=session)
    require(reply == {'jsonrpc': '2.0', 'id': 9, 'result': {}}, 'ping returns an empty result')
    _, _, reply = client.post({'jsonrpc': '2.0', 'id': 10, 'method': 'resources/list'}, session=session)
    require(reply['error']['code'] == -32601, 'an unsupported method is a JSON-RPC -32601 error')

    require(client.post({'jsonrpc': '2.0', 'id': 11, 'method': 'tools/list'})[0] == 400, 'a request without a session id is 400')
    require(client.post({'jsonrpc': '2.0', 'id': 12, 'method': 'tools/list'}, session='unknown')[0] == 404, 'an unknown session is 404')
    require(client.post({'jsonrpc': '2.0', 'id': 13, 'method': 'tools/list'}, session=session,
                        headers={'MCP-Protocol-Version': '1999-01-01'})[0] == 400, 'a mismatched protocol version is 400')
    status, _, reply = client.request('POST', b'{not json', {})
    require(status == 400 and reply['error']['code'] == -32700, 'malformed JSON is a -32700 parse error')
    status, _, _ = client.request('POST', b'[]', {})
    require(status == 400, 'batch arrays are refused with 400')
    status, _, _ = client.request('POST', b'{}', {}, path='/other')
    require(status == 404, 'a path other than /mcp is 404')
    status, _, _ = client.request('POST', b'x' * (demo.MAX_BODY_BYTES + 1), {})
    require(status == 413, 'a body over 64 KiB is refused with 413')
    status, _, _ = client.request('GET', None, {'Mcp-Session-Id': session})
    require(status == 405, 'GET /mcp is 405: no server-sent stream is offered')
    status, _, _ = client.request('DELETE', None, {'Mcp-Session-Id': session})
    require(status == 200, 'DELETE ends the session')
    status, _, _ = client.post({'jsonrpc': '2.0', 'id': 14, 'method': 'tools/list'}, session=session)
    require(status == 404, 'a deleted session is 404, so the client starts a new one')


def flow_keep_alive(port: int) -> None:
    """Regression: a refused POST with a body must not leave bytes that corrupt the next request on the same connection."""
    body = json.dumps({'jsonrpc': '2.0', 'id': 1, 'method': 'tools/list'}).encode()
    connection = http.client.HTTPConnection('127.0.0.1', port, timeout=10)
    connection.request('POST', '/mcp', body=body, headers={'Content-Type': 'application/json'})
    refused = connection.getresponse()
    refused.read()
    require(refused.status == 401 and refused.getheader('Connection') == 'close', 'a refused POST with a body is answered and the connection is closed')
    connection.request('POST', '/mcp', body=body, headers={'Content-Type': 'application/json', 'Authorization': f'Bearer {BEARER}'})
    answer = connection.getresponse()
    reply = json.loads(answer.read())
    connection.close()
    require(answer.status == 400 and reply['error']['code'] == -32600, 'the next request on a new connection is parsed as JSON-RPC, not as leftover bytes')


def flow_no_token() -> None:
    server = demo.make_server('127.0.0.1', 0, None, None)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    try:
        status, response, _ = Client(server.server_address[1], token=None).post({'jsonrpc': '2.0', 'id': 1, 'method': 'initialize', 'params': {}})
        require(status == 200 and response.getheader('Mcp-Session-Id'), 'without MCP_DEMO_TOKEN the server answers without a token')
    finally:
        server.shutdown()
        server.server_close()


def flow_environment() -> None:
    saved = os.environ.pop(demo.TOKEN_ENV, None)
    try:
        require(demo.token_from_environment() is None, 'an unset MCP_DEMO_TOKEN means no token')
        os.environ[demo.TOKEN_ENV] = 'short'
        refused = False
        try:
            demo.token_from_environment()
        except ValueError:
            refused = True
        require(refused, 'a token shorter than 8 characters is refused')
        os.environ[demo.TOKEN_ENV] = BEARER
        require(demo.token_from_environment() == BEARER, 'a valid MCP_DEMO_TOKEN is read')
    finally:
        os.environ.pop(demo.TOKEN_ENV, None)
        if saved is not None:
            os.environ[demo.TOKEN_ENV] = saved


def flow_tls() -> None:
    openssl = shutil.which('openssl')
    if openssl is None:
        print('skip: openssl CLI not found, https flow not run')
        return
    with tempfile.TemporaryDirectory(prefix='mcp-demo-tls-') as folder:
        cert, key = Path(folder, 'cert.pem'), Path(folder, 'key.pem')
        subprocess.run([openssl, 'req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-days', '1', '-subj', '/CN=127.0.0.1',
                        '-addext', 'subjectAltName=IP:127.0.0.1', '-keyout', str(key), '-out', str(cert)],
                       check=True, capture_output=True)
        server = start((str(cert), str(key)))
        try:
            context = ssl.create_default_context(cafile=str(cert))
            status, _, reply = Client(server.server_address[1], context=context).post({'jsonrpc': '2.0', 'id': 1, 'method': 'initialize', 'params': {}})
            require(status == 200 and reply['result']['serverInfo']['name'] == 'nodellm-demo', 'https with the given certificate answers initialize')
        finally:
            server.shutdown()
            server.server_close()


def main() -> int:
    server = start()
    try:
        flow_plain(server.server_address[1])
        flow_keep_alive(server.server_address[1])
    finally:
        server.shutdown()
        server.server_close()
    flow_no_token()
    flow_environment()
    flow_tls()
    print('mcp_demo_server_checks: PASS')
    return 0


if __name__ == '__main__':
    sys.exit(main())
