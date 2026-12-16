#!/usr/bin/env python3
"""NodeLLM demo MCP server: Streamable HTTP (POST /mcp), JSON-RPC 2.0, stdlib only.

Tools are synthetic and harmless: add, word_count, utc_time. Optional bearer token from the MCP_DEMO_TOKEN
environment variable (8-512 printable ASCII characters, no spaces, the app's own rule). Plain http is served
unless --tls-cert and --tls-key name PEM files you provide; the app only trusts certificates the phone trusts.
"""
from __future__ import annotations

import argparse
import datetime
import hmac
import http.server
import json
import os
import socket
import ssl
import sys
import threading
import uuid

PROTOCOL_VERSION = '2025-06-18'
SERVER_NAME = 'nodellm-demo'
SERVER_VERSION = '1.0.0'
MAX_BODY_BYTES = 65536
MAX_TEXT_CHARS = 10000
TOKEN_ENV = 'MCP_DEMO_TOKEN'
DEFAULT_HOST = '0.0.0.0'
DEFAULT_PORT = 8765
NUMBER = {'type': 'number'}
TOOLS = [
    {'name': 'add', 'description': 'Adds two numbers and returns the sum.',
     'inputSchema': {'type': 'object', 'properties': {'a': NUMBER, 'b': NUMBER}, 'required': ['a', 'b'], 'additionalProperties': False}},
    {'name': 'word_count', 'description': 'Counts the words and characters of a text.',
     'inputSchema': {'type': 'object', 'properties': {'text': {'type': 'string'}}, 'required': ['text'], 'additionalProperties': False}},
    {'name': 'utc_time', 'description': 'Returns the current UTC time in ISO 8601 format.',
     'inputSchema': {'type': 'object', 'properties': {}, 'additionalProperties': False}},
]


class ToolError(Exception):
    """A tool-level failure: sent as an isError result, not as a JSON-RPC error."""


def _number(arguments: dict, key: str) -> float:
    value = arguments.get(key)
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise ToolError(f'{key} must be a number')
    return value


def tool_add(arguments: dict) -> str:
    return str(_number(arguments, 'a') + _number(arguments, 'b'))


def tool_word_count(arguments: dict) -> str:
    text = arguments.get('text')
    if not isinstance(text, str):
        raise ToolError('text must be a string')
    if len(text) > MAX_TEXT_CHARS:
        raise ToolError(f'text is longer than {MAX_TEXT_CHARS} characters')
    return f'{len(text.split())} words, {len(text)} characters'


def tool_utc_time(_arguments: dict) -> str:
    return datetime.datetime.now(datetime.timezone.utc).isoformat(timespec='seconds')


HANDLERS = {'add': tool_add, 'word_count': tool_word_count, 'utc_time': tool_utc_time}


def rpc_result(request_id, result: dict) -> dict:
    return {'jsonrpc': '2.0', 'id': request_id, 'result': result}


def rpc_error(request_id, code: int, message: str) -> dict:
    return {'jsonrpc': '2.0', 'id': request_id, 'error': {'code': code, 'message': message}}


def call_tool(request_id, params: dict) -> dict:
    name = params.get('name')
    arguments = params.get('arguments') or {}
    handler = HANDLERS.get(name) if isinstance(name, str) else None
    if handler is None:
        return rpc_error(request_id, -32602, f'Unknown tool: {name}')
    if not isinstance(arguments, dict):
        return rpc_error(request_id, -32602, 'arguments must be an object')
    try:
        text, failed = handler(arguments), False
    except ToolError as error:
        text, failed = str(error), True
    return rpc_result(request_id, {'content': [{'type': 'text', 'text': text}], 'isError': failed})


def handle_message(message: dict) -> dict:
    """The JSON-RPC response for one request (a message with an id). Notifications never reach this function."""
    request_id = message.get('id')
    method = message.get('method')
    params = message.get('params') or {}
    if not isinstance(method, str) or not isinstance(params, dict):
        return rpc_error(request_id, -32600, 'Invalid request')
    if method == 'initialize':
        return rpc_result(request_id, {'protocolVersion': PROTOCOL_VERSION, 'capabilities': {'tools': {'listChanged': False}},
                                       'serverInfo': {'name': SERVER_NAME, 'version': SERVER_VERSION}})
    if method == 'ping':
        return rpc_result(request_id, {})
    if method == 'tools/list':
        return rpc_result(request_id, {'tools': TOOLS})
    if method == 'tools/call':
        return call_tool(request_id, params)
    return rpc_error(request_id, -32601, f'Method not found: {method}')


class SessionStore:
    """Session ids issued by initialize. A request with an unknown id gets 404, which tells the client to start again."""

    def __init__(self) -> None:
        self._ids: set = set()
        self._lock = threading.Lock()

    def open(self) -> str:
        session = uuid.uuid4().hex
        with self._lock:
            self._ids.add(session)
        return session

    def has(self, session: str) -> bool:
        with self._lock:
            return session in self._ids

    def close(self, session: str) -> bool:
        with self._lock:
            if session not in self._ids:
                return False
            self._ids.discard(session)
            return True


class McpDemoHandler(http.server.BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'
    timeout = 30

    def log_message(self, format: str, *args) -> None:
        sys.stderr.write(f'{self.command} {self.path} {args[1] if len(args) > 1 else ""}\n')

    def do_GET(self) -> None:
        if not self._authorized():
            return self._refuse(401, headers={'WWW-Authenticate': 'Bearer'})
        self._send(404 if self.path != '/mcp' else 405)

    def do_DELETE(self) -> None:
        if not self._authorized():
            return self._refuse(401, headers={'WWW-Authenticate': 'Bearer'})
        session = self.headers.get('Mcp-Session-Id')
        if session is None:
            return self._send(400, rpc_error(None, -32600, 'Mcp-Session-Id header is required'))
        self._send(200 if self.server.sessions.close(session) else 404)

    def do_POST(self) -> None:
        size = self._body_size()
        if size < 0:
            return self._refuse(400, rpc_error(None, -32600, 'A Content-Length header is required'))
        if size > MAX_BODY_BYTES:
            return self._refuse(413, rpc_error(None, -32600, 'Request body too large'))
        # The body is read before any reply, so a refused request cannot leave bytes behind on a keep-alive connection.
        raw = self.rfile.read(size)
        if not self._authorized():
            return self._refuse(401, headers={'WWW-Authenticate': 'Bearer'})
        if self.path != '/mcp':
            return self._send(404)
        try:
            message = json.loads(raw)
        except ValueError:
            return self._send(400, rpc_error(None, -32700, 'Parse error'))
        if not isinstance(message, dict):
            return self._send(400, rpc_error(None, -32600, 'Batches and non-object messages are not supported'))
        if message.get('method') == 'initialize':
            session = self.server.sessions.open()
            return self._send(200, handle_message(message), headers={'Mcp-Session-Id': session})
        session = self.headers.get('Mcp-Session-Id')
        if session is None:
            return self._send(400, rpc_error(None, -32600, 'Mcp-Session-Id header is required after initialize'))
        if not self.server.sessions.has(session):
            return self._send(404, rpc_error(None, -32600, 'Unknown or expired session'))
        version = self.headers.get('MCP-Protocol-Version')
        if version not in (None, PROTOCOL_VERSION):
            return self._send(400, rpc_error(None, -32600, f'Unsupported protocol version: {version}'))
        if 'id' not in message:
            return self._send(202)  # notifications such as notifications/initialized carry no reply body
        self._send(200, handle_message(message))

    def _authorized(self) -> bool:
        expected = self.server.bearer
        if expected is None:
            return True
        presented = self.headers.get('Authorization', '')
        return hmac.compare_digest(presented.encode(), f'Bearer {expected}'.encode())

    def _body_size(self) -> int:
        try:
            return int(self.headers.get('Content-Length', '-1'))
        except ValueError:
            return -1

    def _refuse(self, status: int, body=None, headers: dict = None) -> None:
        """An early refusal: the connection closes after the reply, so unread request bytes are never parsed as a request."""
        self.close_connection = True
        self._send(status, body, {**(headers or {}), 'Connection': 'close'})

    def _send(self, status: int, body=None, headers: dict = None) -> None:
        payload = b'' if body is None else json.dumps(body).encode()
        self.send_response(status)
        for name, value in (headers or {}).items():
            self.send_header(name, value)
        if payload:
            self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(payload)))
        self.end_headers()
        if payload:
            self.wfile.write(payload)


class DemoServer(http.server.ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True

    def __init__(self, address: tuple, bearer: str | None, tls: tuple | None) -> None:
        super().__init__(address, McpDemoHandler)
        self.bearer = bearer
        self.sessions = SessionStore()
        if tls is not None:
            context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            context.load_cert_chain(certfile=tls[0], keyfile=tls[1])
            self.socket = context.wrap_socket(self.socket, server_side=True)


def make_server(host: str, port: int, bearer: str | None = None, tls: tuple | None = None) -> DemoServer:
    """A bound, not yet serving, demo server. Port 0 picks an ephemeral port (used by the self-check)."""
    return DemoServer((host, port), bearer, tls)


def token_from_environment() -> str | None:
    """The optional bearer token. Validated with the app's rule so a token the app would refuse is caught here."""
    raw = os.environ.get(TOKEN_ENV)
    if raw is None or raw == '':
        return None
    if not 8 <= len(raw) <= 512 or not all(33 <= ord(char) <= 126 for char in raw):
        raise ValueError(f'{TOKEN_ENV} must be 8-512 printable ASCII characters without spaces')
    return raw


def lan_address() -> str:
    """The address this machine uses on its default route. A UDP connect only selects the route; no packet is sent."""
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as probe:
        try:
            probe.connect(('192.0.2.1', 9))
            return probe.getsockname()[0]
        except OSError:
            return '127.0.0.1'


def parse_args(argv: list | None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--host', default=DEFAULT_HOST, help='address to bind (default: %(default)s, all interfaces)')
    parser.add_argument('--port', type=int, default=DEFAULT_PORT, help='TCP port (default: %(default)s)')
    parser.add_argument('--tls-cert', help='PEM certificate chain; with --tls-key serves https')
    parser.add_argument('--tls-key', help='PEM private key for --tls-cert')
    args = parser.parse_args(argv)
    if not 0 <= args.port <= 65535:
        parser.error('--port must be between 0 and 65535')
    if bool(args.tls_cert) != bool(args.tls_key):
        parser.error('--tls-cert and --tls-key must be given together')
    return args


def main(argv: list | None = None) -> int:
    args = parse_args(argv)
    try:
        bearer = token_from_environment()
    except ValueError as error:
        print(f'error: {error}', file=sys.stderr)
        return 2
    tls = (args.tls_cert, args.tls_key) if args.tls_cert else None
    server = make_server(args.host, args.port, bearer, tls)
    shown_host = lan_address() if args.host in ('0.0.0.0', '::') else args.host
    scheme = 'https' if tls else 'http'
    print(f'NodeLLM demo MCP server listening on {args.host}:{server.server_address[1]}')
    print(f'Enter this server URL in the app: {scheme}://{shown_host}:{server.server_address[1]}/mcp')
    print(f'Bearer token: {"required (MCP_DEMO_TOKEN)" if bearer else "none (set MCP_DEMO_TOKEN to require one)"}', flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
    return 0


if __name__ == '__main__':
    sys.exit(main())
