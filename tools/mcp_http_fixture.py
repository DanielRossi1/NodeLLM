"""Loopback-only MCP wire fixture. All tools, credentials and results are synthetic."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import threading
import time

COUNTS = {}
LOCK = threading.Lock()
SESSION = 'owned-fixture-session'
TOKEN = 'owned-fixture-token'
TOOL = {'name':'echo','description':'Synthetic fixture only','inputSchema':{'type':'object','properties':{}}}


class Handler(BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'
    def log_message(self, *_args): pass

    def do_POST(self):
        size = int(self.headers.get('Content-Length','0'))
        if size < 0 or size > 65536: return self.reply(413,{'error':'Fixture request too large'})
        request = json.loads(self.rfile.read(size))
        method = request.get('method'); mode = self.path.strip('/')
        if self.headers.get('Authorization') != 'Bearer '+TOKEN: return self.reply(401,{})
        with LOCK:
            key = (mode,method); COUNTS[key] = COUNTS.get(key,0)+1; count = COUNTS[key]
        if mode == 'deep':
            return self.reply(200,b'{"jsonrpc":"2.0","id":'+str(request['id']).encode()+b',"result":{"deep":'+b'['*5000+b']'*5000+b'}}')
        if method == 'initialize':
            return self.reply(200,{'jsonrpc':'2.0','id':request['id'],'result':{
                'protocolVersion':'2025-06-18','capabilities':{'tools':{}},'serverInfo':{'name':'owned-fixture','version':'1'}}},session=True)
        if self.headers.get('Mcp-Session-Id') != SESSION: return self.reply(400,{'error':'Missing fixture session'})
        if self.headers.get('MCP-Protocol-Version') != '2025-06-18': return self.reply(400,{'error':'Missing negotiated version'})
        if method == 'notifications/initialized': return self.reply(202,None)
        if method not in ['tools/list','tools/call']: return self.reply(400,{})
        if count > 32: return self.reply(508,{'error':'Fixture safety ceiling'})
        if mode == 'expired-session' and count == 1: return self.reply(404,{'error':'Session expired'})
        if mode == 'redirect':
            self.send_response(307);self.send_header('Location','/must-not-follow')
            self.send_header('Content-Length','0');self.end_headers();return
        if mode == 'oversized': return self.reply(200,b'x'*(1048576+1))
        result = {'tools':[TOOL]} if method=='tools/list' else {'content':[{'type':'text','text':'owned fixture reply'}],'isError':False}
        if mode in ['repeated-cursor','fresh-cursor'] and method=='tools/list':
            result = {'tools':[],'nextCursor':'same' if mode=='repeated-cursor' else str(count)}
        message = {'jsonrpc':'2.0','id':request['id'],'result':result}
        if mode=='rpc-error': message = {'jsonrpc':'2.0','id':request['id'],'error':{'code':-32603,'message':'Synthetic fixture error'}}
        if mode=='sse-open':
            notification = {'jsonrpc':'2.0','method':'notifications/message','params':{'data':'fixture progress'}}
            wrong = {'jsonrpc':'2.0','id':99999,'result':{'tools':[]}}
            body = ''.join('data: '+json.dumps(value)+'\r\n\r\n' for value in [notification,wrong,message]).encode()
            self.send_response(200);self.send_header('Content-Type','text/event-stream')
            self.send_header('Transfer-Encoding','chunked');self.end_headers()
            try:
                self.wfile.write(f'{len(body):x}\r\n'.encode()+body+b'\r\n');self.wfile.flush()
                time.sleep(3)
                self.wfile.write(b'0\r\n\r\n');self.wfile.flush()
            except (BrokenPipeError,ConnectionResetError): pass
            return
        return self.reply(200,message)

    def do_DELETE(self):
        with LOCK:
            key = (self.path.strip('/'),'DELETE'); COUNTS[key] = COUNTS.get(key,0)+1
        if self.headers.get('Authorization') != 'Bearer '+TOKEN: return self.reply(401,{})
        return self.reply(200 if self.headers.get('Mcp-Session-Id') == SESSION else 404,None)

    def reply(self,status,data,session=False):
        payload = b'' if data is None else data if isinstance(data,bytes) else json.dumps(data).encode()
        self.send_response(status);self.send_header('Content-Type','application/json')
        self.send_header('Content-Length',str(len(payload)))
        if session:self.send_header('Mcp-Session-Id',SESSION)
        self.end_headers()
        try:self.wfile.write(payload)
        except (BrokenPipeError,ConnectionResetError):pass


def create():
    server=ThreadingHTTPServer(('127.0.0.1',0),Handler)
    server.daemon_threads=True
    return server


if __name__=='__main__':
    server=create()
    print(json.dumps({'url':f'http://127.0.0.1:{server.server_address[1]}','fakeToken':TOKEN}),flush=True)
    try:server.serve_forever()
    except KeyboardInterrupt:pass
    finally:server.server_close()
