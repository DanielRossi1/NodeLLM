"""Diagnostic transport must release only its own ADB forward on every failed connection path."""
import base64
import hashlib
import subprocess
from unittest.mock import MagicMock,patch
from eval.cdp import Page

adb=['fixture-adb','-s','fixture-device'];port=12345
with patch('eval.cdp.subprocess.check_output')as output,patch('eval.cdp.subprocess.check_call')as forward,\
        patch('eval.cdp.subprocess.call')as remove,patch('eval.cdp.urllib.request.urlopen')as http,\
        patch('eval.cdp.json.load')as pages,patch('eval.cdp.socket.create_connection')as connect,\
        patch('eval.cdp.os.urandom',return_value=b'x'*16):
    def setup(items):
        output.side_effect=['123','@webview_devtools_remote_123'];forward.reset_mock();remove.reset_mock()
        pages.side_effect=None;pages.return_value=items;connect.reset_mock();connect.return_value=MagicMock()
    def rejected(expected):
        try:Page(adb,'nodellm.android',port);raise AssertionError('Invalid connection accepted')
        except expected:pass
        assert remove.call_args.args[0]==adb+['forward','--remove','tcp:12345'];remove.assert_called_once()
    setup([]);rejected(RuntimeError);connect.assert_not_called()
    assert '--no-rebind'in forward.call_args.args[0]
    http.return_value.__exit__.assert_called()
    setup([]);pages.side_effect=ValueError('Invalid page list');rejected(ValueError)
    page_list=[{'url':'https://nodellm.local/','webSocketDebuggerUrl':'ws://127.0.0.1:12345/devtools/page/fixture'}]
    for received,error in [(b'',ConnectionError),(b'HTTP/1.1 400 Bad Request\r\n\r\n',ConnectionError),
                           (b'a'*16385,ConnectionError),(b'HTTP/1.1 101 Switching Protocols\r\nSec-WebSocket-Accept: wrong\r\n\r\n',ConnectionError)]:
        setup(page_list);connection=connect.return_value;connection.recv.return_value=received
        rejected(error);connection.close.assert_called_once()
    setup(page_list);connection=connect.return_value
    key=base64.b64encode(b'x'*16).decode()
    accepted=base64.b64encode(hashlib.sha1((key+'258EAFA5-E914-47DA-95CA-C5AB0DC85B11').encode()).digest())
    connection.recv.return_value=b'HTTP/1.1 101 Switching Protocols\r\nSec-WebSocket-Accept: '+accepted+b'\r\n\r\n'
    page=Page(adb,'nodellm.android',port);assert page.sequence==0 and page.buffer==b''
    connection.settimeout.assert_called_with(900);page.close();page.close();connection.close.assert_called_once();remove.assert_called_once()
    setup([]);forward.side_effect=subprocess.CalledProcessError(1,['forward','--no-rebind'])
    try:Page(adb,'nodellm.android',port);raise AssertionError('Existing forward was rebound')
    except subprocess.CalledProcessError:pass
    remove.assert_not_called();connect.assert_not_called();forward.side_effect=None
    setup([]);output.side_effect=['123','no WebView here']
    try:Page(adb,'nodellm.android',port);raise AssertionError('Missing WebView accepted')
    except RuntimeError:pass
    forward.assert_not_called();remove.assert_not_called()
print('CDP transport passed: absent page/list failure/EOF/oversized/rejected upgrade cleanup, valid upgrade, no rebind and idempotent close')
