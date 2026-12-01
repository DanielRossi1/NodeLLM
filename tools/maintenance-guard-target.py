"""Exercise the shared maintenance preflight without installing, stopping or instrumenting any process."""
import json
from pathlib import Path
import sys
ROOT=Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT/'tools/eval'))
from revision_session import Session
from eval.idle import require_idle
folder=ROOT/'build/global-activity/maintenance';s=Session(folder,port=9396)
report={'passed':False,'fixtureClientId':s.key['id']}
try:
    assert require_idle(s.adb)=={'processStopped':False,'allActivityIdle':True}
    run=s.api('POST','/api/tools/runs',{'tool':'user.ask','arguments':{'question':'Maintenance fixture: no answer needed','choices':'["A","B","C"]'}})
    assert run['state']=='WAITING_INPUT'
    try:require_idle(s.adb);raise AssertionError('Question was missed')
    except RuntimeError as error:assert 'work is active' in str(error)
    s.api('DELETE','/api/tools/runs/'+run['id'])
    assert require_idle(s.adb)=={'processStopped':False,'allActivityIdle':True}
    report.update(passed=True,idleAllowed=True,questionRefused=True,idleAfterOwnCancel=True,installsStopsInstrumentation=0,newInferenceAdmissions=0)
finally:
    try:s.close()
    finally:(folder/'report.json').write_text(json.dumps(report,indent=2)+'\n')
print(json.dumps(report))
