"""Maintenance runner guard: refuse busy/unknown app state before any destructive command."""
from types import SimpleNamespace
from unittest.mock import MagicMock,patch
from eval.idle import require_idle

with patch('eval.idle.subprocess.run')as process,patch('eval.idle.Page')as connect,patch('eval.idle.socket.socket')as listener:
    listener.return_value.__enter__.return_value.getsockname.return_value=('127.0.0.1',12345)
    process.return_value=SimpleNamespace(returncode=1,stdout='')
    assert require_idle(['fixture-adb'])=={'processStopped':True};connect.assert_not_called()
    process.return_value=SimpleNamespace(returncode=2,stdout='')
    try:require_idle(['fixture-adb']);raise AssertionError('Unknown process result accepted')
    except RuntimeError:pass
    connect.assert_not_called()
    process.return_value=SimpleNamespace(returncode=0,stdout='123')
    page=MagicMock();connect.return_value=page
    for node in [{},{'engineBusy':False},{'engineBusy':False,'activity':{'busy':True}},
                 {'engineBusy':True,'activity':{'busy':False}},{'engineBusy':False,'activity':{'busy':None}}]:
        page.evaluate.return_value=node
        try:require_idle(['fixture-adb']);raise AssertionError('Busy or missing activity accepted')
        except RuntimeError:pass
        page.close.assert_called();page.reset_mock()
    for download in [None,'DOWNLOADING','VERIFYING','PAUSING','CANCELLING','UNKNOWN']:
        page.evaluate.return_value={'engineBusy':False,'activity':{'busy':False},'downloadState':download}
        try:require_idle(['fixture-adb']);raise AssertionError('Active or missing download accepted')
        except RuntimeError:pass
    page.evaluate.return_value={'engineBusy':False,'activity':{'busy':False},'downloadState':'IDLE'}
    assert require_idle(['fixture-adb'])=={'processStopped':False,'allActivityIdle':True};page.close.assert_called()
    # Regression (17 October): just after an install the debugging socket is not there yet; the guard waits, then still checks.
    with patch('eval.idle.time.sleep'):
        connect.side_effect=[RuntimeError('WebView debugging socket x not found'),page];page.reset_mock()
        assert require_idle(['fixture-adb'])=={'processStopped':False,'allActivityIdle':True} and connect.call_count>=2
        connect.side_effect=RuntimeError('WebView debugging socket x not found')
        try:require_idle(['fixture-adb']);raise AssertionError('A socket that never appears was accepted')
        except RuntimeError:pass
        connect.side_effect=None
    assert all(call.args[0][1:]==['shell','pidof','nodellm.android']for call in process.call_args_list)
print('Maintenance guard passed: stopped/idle allowed, busy/missing/download/errors refused, read-only commands and closed CDP')
