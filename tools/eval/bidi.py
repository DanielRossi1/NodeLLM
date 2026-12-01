"""Minimal localhost WebDriver BiDi client: evaluate in the page realm, sharing its module state."""
import base64
import hashlib
import json
import os
import socket
import struct
from urllib.parse import urlsplit


class BrowserProtocol:
    def __init__(self,url):
        address=urlsplit(url)
        assert address.scheme=='ws' and address.hostname in ('localhost','127.0.0.1','::1')
        self.socket=socket.create_connection((address.hostname,address.port),timeout=240)
        self.buffer=b'';self.sequence=0
        key=base64.b64encode(os.urandom(16)).decode()
        self.socket.sendall((f'GET {address.path} HTTP/1.1\r\nHost: {address.netloc}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\n\r\n').encode())
        while b'\r\n\r\n' not in self.buffer:self.buffer+=self.socket.recv(4096)
        header,self.buffer=self.buffer.split(b'\r\n\r\n',1)
        accept=base64.b64encode(hashlib.sha1((key+'258EAFA5-E914-47DA-95CA-C5AB0DC85B11').encode()).digest())
        assert header.startswith(b'HTTP/1.1 101') and accept in header
        self.context=self.call('browsingContext.getTree',{})['contexts'][0]['context']

    def read(self,count):
        while len(self.buffer)<count:
            chunk=self.socket.recv(65536)
            if not chunk:raise ConnectionError('Browser protocol socket closed')
            self.buffer+=chunk
        data,self.buffer=self.buffer[:count],self.buffer[count:];return data

    def call(self,method,params):
        self.sequence+=1
        data=json.dumps({'id':self.sequence,'method':method,'params':params}).encode();mask=os.urandom(4);size=len(data)
        head=b'\x81'+(bytes([0x80|size]) if size<126 else b'\xfe'+struct.pack('>H',size) if size<65536 else b'\xff'+struct.pack('>Q',size))
        self.socket.sendall(head+mask+bytes(byte^mask[i%4] for i,byte in enumerate(data)))
        while True:
            first,second=self.read(2);size=second&127
            if size==126:size=struct.unpack('>H',self.read(2))[0]
            elif size==127:size=struct.unpack('>Q',self.read(8))[0]
            assert first==0x81 and not second&128,'Expected one unmasked browser text frame'
            message=json.loads(self.read(size))
            if message.get('id')!=self.sequence:continue
            if message.get('type')=='error':raise RuntimeError(message.get('message',message.get('error')))
            return message['result']

    def evaluate(self,expression):
        result=self.call('script.evaluate',{'expression':expression,'target':{'context':self.context},'awaitPromise':True})
        if result['type']=='exception':raise RuntimeError(result['exceptionDetails']['text'])
        return result['result'].get('value')

    def close(self):
        self.socket.close()
