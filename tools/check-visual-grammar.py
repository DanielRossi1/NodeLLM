"""Host-only native regression with explicitly supplied existing local GGUF vocabularies. No inference/download."""
from pathlib import Path
import argparse
import datetime
import hashlib
import json
import os
import platform
import subprocess
import uuid

ROOT = Path(__file__).resolve().parents[1]

def sha(path):
    digest = hashlib.sha256()
    with path.open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            digest.update(chunk)
    return digest.hexdigest()

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('models', nargs='+', type=Path, help='Existing GGUF files inside this repository')
    args = parser.parse_args()
    models = [path.resolve() for path in args.models]
    for model in models:
        if not model.is_relative_to(ROOT) or not model.is_file():
            parser.error('Every model must be an existing local repository file')
    source = ROOT / 'build/llama-patched'
    if not source.is_dir():
        source = ROOT / '.tools/llama.cpp'
    folder = ROOT / 'build/grammar-host'
    folder.mkdir(exist_ok=True)
    run = folder / ('run-' + datetime.datetime.now(datetime.timezone.utc).strftime('%Y%m%dT%H%M%SZ-') + uuid.uuid4().hex[:8])
    run.mkdir()
    environment = {**os.environ, 'TMPDIR': str(ROOT / 'build/tmp')}
    def command(arguments, name):
        with (run / name).open('x') as log:
            subprocess.run(arguments, cwd=ROOT, env=environment, stdout=log, stderr=subprocess.STDOUT, check=True)
    command(['cmake', '-S', str(ROOT / 'native/host-tests'), '-B', str(folder / 'compile'),
             '-DLLAMA_SOURCE_DIR=' + str(source), '-DCMAKE_BUILD_TYPE=Release'], 'configure.log')
    tests = [('visual-grammar-tests', 'test-fixtures/visual-grammar'), ('structured-grammar-tests', 'test-fixtures/structured-grammar')]
    command(['cmake', '--build', str(folder / 'compile'), '--target', *[name for name, _ in tests], '--parallel', '4'], 'build.log')
    results = []
    for index, model in enumerate(models):
        for name, fixtures in tests:
            output = run / f'{name}-{index}.json'
            with output.open('x') as out, (run / f'{name}-{index}.log').open('x') as err:
                result = subprocess.run([str(folder / 'compile' / name), str(model), str(ROOT / fixtures)],
                                        cwd=ROOT, env=environment, stdout=out, stderr=err)
            results.append(dict(test=name, model=str(model.relative_to(ROOT)), sha256=sha(model), exitCode=result.returncode,
                                report=output.name, passed=result.returncode == 0))
    files = [*ROOT.glob('native/*grammar*'), ROOT / 'native/sampling.cpp', ROOT / 'native/sampling.hpp',
             *ROOT.glob('test-fixtures/*-grammar/*.json')]
    report = dict(status='PASS_HOST_ONLY' if all(item['passed'] for item in results) else 'FAIL',
                  createdAt=datetime.datetime.now(datetime.timezone.utc).isoformat(), inferenceRun=False,
                  androidTested=False, installedCandidateChanged=False, host=platform.platform(),
                  llamaManifest=json.loads((ROOT / '.tools/manifest.json').read_text())['llama.cpp'],
                  headerSha256=sha(source / 'include/llama.h'), binarySha256=sha(folder / 'compile/visual-grammar-tests'), models=results,
                  sources={str(path.relative_to(ROOT)): sha(path) for path in files if path.is_file()},
                  limits=['synthetic logits, no model inference or latency claim',
                          'MiniCPM1B does not attest MiniCPM2B on phone',
                          'clone/reset models discarded partial state; not JNI cancellation',
                          'grammar-valid semantic counterexamples remain accepted; preflight required'])
    (run / 'validation.json').write_text(json.dumps(report, indent=2) + '\n')
    print(json.dumps(dict(status=report['status'], report=str(run / 'validation.json'))), flush=True)
    return 0 if all(item['passed'] for item in results) else 1

if __name__ == '__main__':
    raise SystemExit(main())
