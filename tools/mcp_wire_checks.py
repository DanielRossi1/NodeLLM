"""Run an already-compiled McpWireFixtureChecksKt against an owned local MCP fixture."""
import argparse
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import sys
import threading

sys.path.insert(0,str(Path(__file__).resolve().parent))
from host_toolchain import ToolchainError,java_tool

root=Path(__file__).resolve().parents[1]
folder=root/'build/mcp-wire';folder.mkdir(parents=True,exist_ok=True)
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--classpath',required=True,help='Repository-local compiled test classes/jars, including Gson and Kotlin runtime')
parser.add_argument('--java',default=None,help='JDK java executable; default: NODELLM_JAVA_HOME, JAVA_HOME, .tools/jdk, PATH')
args=parser.parse_args()
for entry in args.classpath.split(os.pathsep):
    path=Path(entry).resolve()
    if not path.is_relative_to(root) or not path.exists():parser.error('Classpath entries must exist inside the repository')
try:java=Path(args.java or java_tool('java')).resolve()
except ToolchainError as error:parser.error(str(error))
if not java.is_file():parser.error('Set --java to an existing JDK executable')
spec=importlib.util.spec_from_file_location('owned_mcp_fixture',root/'tools/mcp_http_fixture.py')
fixture=importlib.util.module_from_spec(spec);spec.loader.exec_module(fixture)
server=fixture.create();thread=threading.Thread(target=server.serve_forever,daemon=True);thread.start()
temporary=folder/'mcp-jvm-tmp';temporary.mkdir(exist_ok=True)
preferences=folder/'mcp-jvm-prefs';preferences.mkdir(exist_ok=True)
report={'scope':'Owned host MCP HTTP/SSE wire fixture; no Android or external service','compiledByRunner':False}
try:
    with (folder/'mcp-wire-client.log').open('w') as log:
        result=subprocess.run([str(java),f'-Djava.io.tmpdir={temporary}',f'-Djava.util.prefs.userRoot={preferences}',
            '-cp',args.classpath,'nodellm.gateway.McpWireFixtureChecksKt',f'http://127.0.0.1:{server.server_address[1]}'],
            cwd=root,stdout=log,stderr=subprocess.STDOUT,timeout=20,check=False)
    report.update(passed=result.returncode==0,returncode=result.returncode,
        calls=[{'mode':mode,'method':method,'count':count} for (mode,method),count in fixture.COUNTS.items()])
except BaseException as error:
    report.update(passed=False,error=repr(error))
    raise
finally:
    server.shutdown();server.server_close();thread.join(timeout=5)
    (folder/'mcp-wire-report.json').write_text(json.dumps(report,indent=2)+'\n')
print(json.dumps(report))
if not report['passed']:raise SystemExit(1)
