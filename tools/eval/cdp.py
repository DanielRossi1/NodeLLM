"""Minimal Chrome DevTools client for the app's own debuggable WebView (stdlib only)."""
import base64
import hashlib
import json
import os
import re
import socket
import struct
import subprocess
import urllib.request


class Page:
    """Evaluates JavaScript in the NodeLLM page reached through `adb forward`."""

    def __init__(self, adb, package, port):
        pid = subprocess.check_output(adb + ["shell", "pidof", package], text=True).strip()
        sockets = subprocess.check_output(adb + ["shell", "cat", "/proc/net/unix"], text=True)
        name = f"webview_devtools_remote_{pid}"
        if not re.search(rf"@{name}\b", sockets):
            raise RuntimeError(f"WebView debugging socket {name} not found: is the debug app open?")
        self.adb, self.port = adb, port
        self.socket = None; self.forwarded = False
        try:
            subprocess.check_call(adb + ["forward", "--no-rebind", f"tcp:{port}", f"localabstract:{name}"], stdout=subprocess.DEVNULL)
            self.forwarded = True
            with urllib.request.urlopen(f"http://127.0.0.1:{port}/json", timeout=10) as response:
                pages = json.load(response)
            page = next((item for item in pages if item.get("url", "").startswith("https://nodellm.local/")), None)
            if page is None:raise RuntimeError("No NodeLLM local WebView page is available; current phone UI was left unchanged.")
            path = page["webSocketDebuggerUrl"].split(f":{port}", 1)[1]
            self.socket = socket.create_connection(("127.0.0.1", port), timeout=10)
            self._handshake(path)
            self.socket.settimeout(900); self.sequence = 0
        except BaseException:
            self.close(); raise

    def _handshake(self, path):
        key = base64.b64encode(os.urandom(16)).decode()
        self.socket.sendall((f"GET {path} HTTP/1.1\r\nHost: 127.0.0.1:{self.port}\r\nUpgrade: websocket\r\n"
                             f"Connection: Upgrade\r\nSec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\n\r\n").encode())
        self.buffer = b""
        while b"\r\n\r\n" not in self.buffer:
            chunk = self.socket.recv(4096)
            if not chunk:raise ConnectionError("DevTools socket closed during handshake")
            self.buffer += chunk
            if len(self.buffer) > 16_384:raise ConnectionError("DevTools handshake exceeds 16 KiB")
        header, self.buffer = self.buffer.split(b"\r\n\r\n", 1)
        lines = header.decode("ascii").split("\r\n")
        headers = {name.lower(): value.strip() for name, value in (line.split(":", 1) for line in lines[1:])}
        expected = base64.b64encode(hashlib.sha1((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").encode()).digest()).decode()
        if lines[0].split()[1] != "101" or headers.get("sec-websocket-accept") != expected:
            raise ConnectionError("DevTools WebSocket upgrade was rejected")

    def _read(self, count):
        while len(self.buffer) < count:
            chunk = self.socket.recv(65536)
            if not chunk:
                raise ConnectionError("DevTools socket closed")
            self.buffer += chunk
        data, self.buffer = self.buffer[:count], self.buffer[count:]
        return data

    def _send(self, message):
        data, mask = json.dumps(message).encode(), os.urandom(4)
        size = len(data)
        head = bytes([0x81]) + (bytes([0x80 | size]) if size < 126 else
                                bytes([0xFE]) + struct.pack(">H", size) if size < 65536 else bytes([0xFF]) + struct.pack(">Q", size))
        self.socket.sendall(head + mask + bytes(byte ^ mask[index % 4] for index, byte in enumerate(data)))

    def _receive(self):
        _, second = self._read(2)
        size = second & 127
        if size == 126:
            size = struct.unpack(">H", self._read(2))[0]
        elif size == 127:
            size = struct.unpack(">Q", self._read(8))[0]
        return json.loads(self._read(size))

    def evaluate(self, expression):
        """Awaits the expression's promise and returns its JSON value; raises on page exceptions."""
        self.sequence += 1
        self._send({"id": self.sequence, "method": "Runtime.evaluate",
                    "params": {"expression": expression, "awaitPromise": True, "returnByValue": True}})
        while True:
            message = self._receive()
            if message.get("id") == self.sequence:
                result = message["result"]
                if "exceptionDetails" in result:
                    raise RuntimeError(result["exceptionDetails"].get("exception", {}).get("description", "page error"))
                return result["result"].get("value")

    def close(self):
        try:
            if self.socket is not None:self.socket.close(); self.socket = None
        finally:
            if self.forwarded:
                self.forwarded = False
                subprocess.call(self.adb + ["forward", "--remove", f"tcp:{self.port}"], stderr=subprocess.DEVNULL)
