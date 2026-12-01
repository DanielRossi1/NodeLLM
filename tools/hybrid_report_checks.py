"""Check actual shell reporting with a synthetic Java boundary, never real KV cases."""
from pathlib import Path
import json
import os
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
lines = (ROOT / 'tools/check.sh').read_text().splitlines()
start = next(i for i, line in enumerate(lines) if line.startswith('hybrid_dir='))
end = lines.index('bash tools/shutdown_checks.sh', start)
block = '\n'.join(lines[start:end])
synthetic = r'''
set -euo pipefail
runtime_classpath=synthetic
java() {
    case "$*" in
        *HybridHeaderChecksKt*)
            if [[ "$REPORT_FIXTURE_MODE" == header-fails ]]; then
                printf '%s\n' '{"kind":"header","passed":false,"synthetic":true}'; return 7
            fi
            printf '%s\n' '{"kind":"header","passed":true,"synthetic":true}' ;;
        *HybridApiChecksKt*)
            if [[ "$REPORT_FIXTURE_MODE" == api-fails ]]; then
                printf '%s\n' '{"kind":"api","passed":false,"synthetic":true}'; return 9
            fi
            printf '%s\n' '{"kind":"api","passed":true,"synthetic":true}' ;;
        *) printf '%s\n' 'Unexpected synthetic Java call' >&2; return 13 ;;
    esac
}
'''
results = []
with tempfile.TemporaryDirectory(prefix='hybrid-report-fixture-', dir=ROOT / 'build') as temporary:
    for mode, status, count in [('success', 0, 2), ('header-fails', 7, 1), ('api-fails', 9, 2)]:
        folder = Path(temporary) / mode
        folder.mkdir()
        env = dict(os.environ, TMPDIR=str(folder), REPORT_FIXTURE_MODE=mode)
        result = subprocess.run(['bash'], input=synthetic + block, cwd=ROOT, env=env,
                                capture_output=True, text=True, timeout=10)
        reports = [json.loads(line) for line in result.stdout.splitlines() if line.startswith('{')]
        assert result.returncode == status, (mode, result.returncode, result.stderr)
        assert len(reports) == count and all(row['synthetic'] for row in reports), (mode, result.stdout)
        assert ('Hybrid KV checks passed:' in result.stdout) == (status == 0), mode
        assert all(row['passed'] for row in reports) == (status == 0), mode
        retained = list(folder.rglob('*.json'))
        assert bool(retained) == (status != 0), (mode, retained)
        results.append({'mode': mode, 'exit': status, 'jsonReportsLogged': count,
                        'failedFilesRetained': bool(retained), 'passed': True})
print(json.dumps({'passed': True, 'scope': 'Actual reporting shell with synthetic Java; no real KV/model/device runs',
                  'cases': results}))
