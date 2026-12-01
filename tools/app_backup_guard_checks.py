"""Exit-code checks for tools/phone-guard.sh. The guard runs in a scratch copy beside a stub app-backup.py (no adb).
Usage: python3 -I tools/app_backup_guard_checks.py
"""
import json, shutil, subprocess, sys, tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
GUARD = ROOT / 'tools/phone-guard.sh'
SCRATCH = ROOT / 'build/backup-guard-checks-tmp'
STUB = '''import json, sys
from pathlib import Path
mode = (Path(__file__).parent / 'mode').read_text().strip()
with open(Path(__file__).parent / 'args.log', 'a') as log:
    log.write(' '.join(sys.argv[1:]) + '\\n')
if '--check' in sys.argv:
    sys.exit(1 if mode == 'check_fail' else 0)
if mode == 'garbage':
    print('not json')
    sys.exit(0)
print(json.dumps({'backup': 'build/backups/20261130T000000Z', 'verified': mode != 'backup_fail'}))
sys.exit(2 if mode == 'backup_fail' else 0)
'''


def run_guard(mode):
    tmp = Path(tempfile.mkdtemp(dir=SCRATCH))
    try:
        (tmp / 'tools').mkdir()
        shutil.copy(GUARD, tmp / 'tools/phone-guard.sh')
        (tmp / 'tools/app-backup.py').write_text(STUB)
        (tmp / 'tools/mode').write_text(mode)
        res = subprocess.run(['bash', str(tmp / 'tools/phone-guard.sh')], capture_output=True, text=True)
        args = (tmp / 'tools/args.log').read_text() if (tmp / 'tools/args.log').exists() else ''
        return res.returncode, res.stdout, res.stderr, args
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


def checks():
    out = []
    rc, stdout, _, args = run_guard('ok')
    out.append(('verified backup and passing check: exit 0 and backup printed', rc == 0 and 'PHONE GUARD OK: ' in stdout
                and 'build/backups/20261130T000000Z' in stdout))
    out.append(('check runs with max-age 600', '--check' in args and '--max-age 600' in args))
    for mode, label in (('backup_fail', 'unverified backup'), ('garbage', 'unreadable backup output'),
                        ('check_fail', 'failing --check')):
        rc, _, stderr, _ = run_guard(mode)
        out.append((f'{label}: non-zero exit and DO NOT MUTATE', rc != 0 and 'PHONE GUARD FAILED — DO NOT MUTATE' in stderr))
    return out


def main():
    SCRATCH.mkdir(parents=True, exist_ok=True)
    results = checks()
    ok = all(passed for _, passed in results)
    print(json.dumps({'app_backup_guard_checks': ok, 'checks': [{'check': n, 'pass': p} for n, p in results]}))
    return 0 if ok else 1


if __name__ == '__main__':
    sys.exit(main())
