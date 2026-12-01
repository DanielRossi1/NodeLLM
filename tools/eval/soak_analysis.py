"""Rescore preserved task evidence without rerunning inference or overwriting raw reports."""
import collections
import json
import math
import re
import statistics
import sys
from pathlib import Path

folder=Path(sys.argv[1]);report=json.loads((folder/'report.json').read_text());groups=collections.defaultdict(list)
rescored=[];samples=[]
for index,run in enumerate(report['runs']):
    name=run['task'];path=folder/f'{index:03}-{name}.json';raw=json.loads(path.read_text()) if path.exists() else None
    passed=run['qualityPassed'];reason=None
    if raw and name in ['python-tool','quoted-csv','csv-assisted']:
        output=raw['result'].get('output','');variant=report['variants'][str(index//8)]
        expected=variant['sumSquares'] if name=='python-tool' else variant['csvTotal']
        passed=bool(re.search(r'\b'+str(expected)+r'\b',output.replace(',','')))
        if name!='python-tool':passed=passed and bool(re.search(r'\b(?:3|three)\b',output,re.I))
        required={'python-tool':['python.execute'],'csv-assisted':['data.csv','code.execute']}.get(name,[])
        passed=passed and all(any(t['tool']==tool and t['state']=='COMPLETED' for t in raw['tools']) for tool in required)
        if passed!=run['qualityPassed']:reason='Validator corrected: thousands separators are valid numeric formatting'
    item={'index':index,'task':name,'qualityPassed':passed,'rawQualityPassed':run['qualityPassed'],'seconds':run['seconds']}
    if reason:item['rescoreReason']=reason
    if name=='question-tool':item['classification']='Question syntax interoperability defect; harness cancelled waiting run, not a runtime crash'
    groups[name].append(item);rescored.append(item)
    samples.extend(run.get(key,{}) for key in ['telemetryBefore','telemetryAfter'])
def percentile(values,q):return sorted(values)[max(0,math.ceil(len(values)*q)-1)]
summary={name:{'runs':len(items),'qualityPasses':sum(i['qualityPassed'] for i in items),
    'medianSeconds':round(statistics.median(i['seconds'] for i in items),2),
    'p90Seconds':percentile([i['seconds'] for i in items],.9)} for name,items in groups.items()}
def extrema(key):
    values=[sample[key] for sample in samples if isinstance(sample.get(key),(int,float))]
    return {'minimum':min(values),'maximum':max(values)} if values else None
analysis={'durationMinutes':report['durationMinutes'],'totalRuns':len(rescored),'qualityPasses':sum(i['qualityPassed'] for i in rescored),
    'apkSha256':'8a9488a0a1024cea86ea9b56b51fbf91dc2de0aebe47abf1421e207bcdc82cf3',
    'hardware':report['hardware'],'threads':report['threads'],'capabilities':report['capabilities'],
    'taskSummary':summary,'runs':rescored,'fixtureCleanup':report['fixtureCleanup'],
    'telemetrySamples':len(samples),'observed':{key:extrema(key) for key in ['batteryTemperatureC','thermalStatus','ramAvailableBytes','processRssBytes','processPeakRssBytes','processCpuPercent']},
    'limits':['Small deterministic tasks, one model and target; not a general intelligence or quality benchmark',
              'Timing includes inference, tools and network; no speedup attribution',
              'Telemetry sampled around tasks; RSS high-water belongs to the app process, not an isolated task',
              'Five question runs cancelled by harness on noncanonical choice syntax; raw runtimeFailures counter is not a crash count',
              'No accelerator/power utilization measured; USB powered, low power mode 0; no separate warmup',
              'Thermal status reached 4 (Critical) despite battery below 43 C; future runner pauses at status >=3, no speed conclusions from this soak']}
(folder/'analysis.json').write_text(json.dumps(analysis,indent=2)+'\n')
print(json.dumps({key:value for key,value in analysis.items() if key not in ['runs','capabilities']},indent=2))
