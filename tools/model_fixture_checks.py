"""CLI guard regression: a missing loaded original must not create a backup or change model."""
from pathlib import Path
import runpy
import sys
from types import SimpleNamespace
from unittest.mock import patch
ROOT=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ROOT/'tools/eval'))
import cdp
state=ROOT/'build/message-hold/null-model-check.json'
state.unlink(missing_ok=True)
class Page:
    def __init__(self,*args):self.closed=False;self.socket=SimpleNamespace(settimeout=lambda value:None)
    def evaluate(self,expression):
        assert '/load' not in expression,'No model mutation before a valid original is captured'
        return {'active':None,'models':[{'id':'fixture','displayName':'Fixture','descriptor':{}}],'task':{'state':'IDLE'}}
    def close(self):self.closed=True
with patch.object(cdp,'Page',Page),patch('subprocess.check_output',return_value='List of devices attached\nfixture-device\tdevice\n'),patch('subprocess.run'),patch('time.sleep'),patch.object(sys,'argv',['model-fixture.py','--match','Fixture','--state',str(state)]):
    try:runpy.run_path(str(ROOT/'tools/model-fixture.py'),run_name='__main__')
    except AssertionError as error:assert 'No loaded original model' in str(error)
    else:raise AssertionError('An unloaded original must abort before selecting a model')
assert not state.exists(),'Never store original=null as a restorable model backup'
print('Model fixture checks passed: missing loaded original aborts before backup or mutation')

# A disconnected viewport must still close its transport and leave an actionable report.
class Disconnected(Page):
    closed=False
    def evaluate(self,expression):
        if expression=='window.__timelineDone===false':return False
        raise ConnectionError('Fixture renderer disconnected')
    def close(self):Disconnected.closed=True
folder=ROOT/'build/message-hold/disconnected-viewport-check'
with patch.object(cdp,'Page',Disconnected),patch('subprocess.check_output',return_value='List of devices attached\nfixture-device\tdevice\n'),patch('subprocess.run'),patch('time.sleep'),patch.object(sys,'argv',['timeline-ui-smoke.py','--report-dir',str(folder)]):
    try:runpy.run_path(str(ROOT/'tools/timeline-ui-smoke.py'),run_name='__main__')
    except SystemExit:pass
    else:raise AssertionError('Disconnected viewport cannot pass')
import json
report=json.loads((folder/'report.json').read_text())
assert Disconnected.closed and not report['passed'] and report['cleanupNeedsRecovery'] and report['pageReportUnavailable']
print('Viewport harness checks passed: disconnected page closes transport, writes failed report and requires recovery')

# Async imports can leave the report undefined on the first poll. Keep observing the same run.
class DelayedReport(Page):
    polls=0
    starts=0
    def evaluate(self,expression):
        if expression.startswith('({done:'):
            DelayedReport.polls+=1
            return {'done':False} if DelayedReport.polls==1 else {'done':True,'report':{'passed':True,'profileRestored':True,'fixtureRemoved':True}}
        if expression=='window.__timelineDone===true':return True
        if 'window.__timelineSmoke().catch' in expression:DelayedReport.starts+=1
        return 'started'
folder=ROOT/'build/message-hold/delayed-viewport-check'
with patch.object(cdp,'Page',DelayedReport),patch('subprocess.check_output',return_value='List of devices attached\nfixture-device\tdevice\n'),patch('subprocess.run'),patch('time.sleep'),patch.object(sys,'argv',['timeline-ui-smoke.py','--report-dir',str(folder)]):
    runpy.run_path(str(ROOT/'tools/timeline-ui-smoke.py'),run_name='__main__')
assert DelayedReport.polls==2 and DelayedReport.starts==1
assert json.loads((folder/'report.json').read_text())['passed']
print('Viewport polling checks passed: delayed imports do not abandon or duplicate the fixture')

class OtherFixture(Page):
    def evaluate(self,expression):
        assert expression=='window.__timelineFixtureTitle','Never read, delete or restart another fixture'
        return 'Viewport-unrelated'
folder=ROOT/'build/message-hold/other-viewport-check';folder.mkdir(parents=True,exist_ok=True)
(folder/'report.json').write_text(json.dumps({'passed':False,'fixtureTitle':'Viewport-owned'}))
with patch.object(cdp,'Page',OtherFixture),patch('subprocess.check_output',return_value='List of devices attached\nfixture-device\tdevice\n'),patch('subprocess.run') as start,patch('time.sleep'),patch.object(sys,'argv',['timeline-ui-smoke.py','--resume','--report-dir',str(folder)]):
    try:runpy.run_path(str(ROOT/'tools/timeline-ui-smoke.py'),run_name='__main__')
    except SystemExit:pass
    else:raise AssertionError('Resume must reject a different page fixture')
    start.assert_not_called()
assert 'differs' in json.loads((folder/'report.json').read_text())['error']
print('Viewport resume checks passed: no Activity launch or cleanup of another fixture')
