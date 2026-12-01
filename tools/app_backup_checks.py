"""Host regression for tools/app-backup.py with a fake phone (no adb): classification, stream race retry, strict tar,
missing shared_prefs, idle gate and --check coverage. Usage: python3 -I tools/app_backup_checks.py
"""
import datetime, json, shutil, sys, tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(Path(__file__).resolve().parent))
from app_backup_fake_phone import FakePhone, NOW, sha  # noqa: E402
from app_backup_policy import classified, compare, coverage, evaluate  # noqa: E402
from app_backup_flow import TAR, MANIFEST, await_idle, take_backup  # noqa: E402
from app_backup_tar import read_tar_members  # noqa: E402

SCRATCH = ROOT / 'build/backup-checks-tmp'
WS, CONV, USER, PROG = 'files/workspace/a.json', 'files/conversations/c.json', 'files/chat/history.json', 'files/models/download.json'
SHARED = 'shared_prefs/node-config.xml'


def sha_map_(fs, names):
    return {n: sha(fs[n]) for n in names if n in fs}


def run_backup(root, phone, retries=5):
    out = root / f'b{len(list(root.iterdir()))}'
    out.mkdir()
    sleeps = []
    when = datetime.datetime.fromtimestamp(NOW, datetime.timezone.utc)
    return take_backup(phone, out, when, sleep=sleeps.append, retries=retries, wait=20), out, sleeps


def refused(fn):
    try:
        fn()
    except SystemExit:
        return True
    return False


def base_files():
    return {WS: b'{"msgs":1}', CONV: b'{"c":1}', USER: b'{"chats":[]}', PROG: b'{"received":100}',
            SHARED: b'<map/>', 'files/models/model.gguf': b'WEIGHTS'}


def checks(root):
    files = base_files()
    local = {WS: sha(files[WS]), CONV: sha(files[CONV]), USER: sha(files[USER]), PROG: sha(files[PROG])}
    plain = [WS, CONV, USER, PROG]
    live_ws = {**files, WS: b'{"msgs":2}', CONV: b'{"c":2}', PROG: b'{"received":200}'}
    out = []

    # Classification of compare() on app-written paths, with no retries involved.
    out.append(('workspace, conversation and progress mismatches classified', compare(local, sha_map_(live_ws, plain), plain) == []))
    out.append(('non-app mismatch fails', compare(local, {**sha_map_(files, plain), USER: sha(b'x')}, plain) ==
                [f'hash_mismatch {USER}']))
    out.append(('missing in tar fails', compare({k: v for k, v in local.items() if k != USER},
                                                sha_map_(files, plain), plain) == [f'missing_in_tar {USER}']))
    out.append(('weight in tar fails', compare({**local, 'files/models/model.gguf': 'x'}, sha_map_(files, plain), plain) ==
                ['unexpected_in_tar files/models/model.gguf']))
    out.append(('classified list records the live change', any(r['path'] == WS and r['changed_during_backup']
               for r in classified(local, sha_map_(live_ws, plain)))))

    # Flow: idle gate, stream race and full backups with the fake phone.
    m, out_dir, sleeps = run_backup(root, FakePhone(files, live_ws, busy=[{WS: NOW - 3}]))
    out.append(('busy workspace: one retry then pass', sleeps == [20] and m['idle_gate']['attempts'] == 2))
    out.append(('changed generation file passes as classified', m['verified'] is True and m['problems'] == []))
    out.append(('classified file recorded as changed', any(c['path'] == WS and c['changed_during_backup']
                                                            for c in m['volatile_files'])))
    out.append(('weights excluded and recorded', [w['path'] for w in m['excluded_weights']] == ['files/models/model.gguf']))
    race, _, race_sleeps = run_backup(root, FakePhone(files, live_ws, busy=[{}, {WS: NOW + 1}]))
    out.append(('race during stream: discarded, retried, then pass', race['verified'] is True and race['stream_attempts'] == 2
                and race_sleeps == [20]))
    out.append(('race through all retries refuses', refused(lambda: run_backup(root, FakePhone(files, busy=[{}, {WS: NOW + 1}] * 6),
                                                                              retries=2))))
    m2, _, _ = run_backup(root, FakePhone(files, busy=[{PROG: NOW - 2}]))
    out.append(('download progress does not block the gate', m2['idle_gate']['attempts'] == 1 and m2['verified']))
    m3, _, _ = run_backup(root, FakePhone(files, {**files, USER: b'changed'}))
    out.append(('non-app change fails the backup', m3['verified'] is False and m3['problems'] == [f'hash_mismatch {USER}']))
    m4, _, _ = run_backup(root, FakePhone(files, tar_omits={USER}))
    out.append(('file missing from tar fails the backup', f'missing_in_tar {USER}' in m4['problems']))
    m5, _, _ = run_backup(root, FakePhone(files, tail=b'tar: had errors\nSkipping to next header\n'))
    out.append(('trailing tar error text fails the backup', m5['verified'] is False and
                'tar has data after the end-of-archive marker' in m5['problems']))
    m6, _, _ = run_backup(root, FakePhone(files, tar_omits={SHARED}))
    out.append(('missing shared_prefs fails the backup', m6['verified'] is False and f'missing_in_tar {SHARED}' in m6['problems']))
    out.append(('app writing through all retries refuses', refused(lambda: run_backup(
        root, FakePhone(files, busy=[{WS: NOW - 1}] * 3), retries=2))))
    _, n = await_idle(FakePhone(files, busy=[{WS: NOW - 1}]), sleeps.append, retries=1, wait=0)
    out.append(('idle gate returns attempt count', n == 2))

    # --check re-derivation on the stored tar.
    members = read_tar_members(out_dir / TAR)[0]
    out.append(('verified backup covers all inventoried files', coverage(m, members) == []))
    out.append(('evaluate passes for fresh bound backup', evaluate(m, sha((out_dir / TAR).read_bytes()),
                                                                  'fake-binding', 600, NOW + 5) == []))
    out.append(('tar altered after manifest is caught', coverage(m, {**members, WS: 'f' * 64}) != []))
    out.append(('inventoried file absent from tar is caught', coverage({**m, 'inventory': {'files': [
        {'path': 'files/gone.json', 'size': 1}] + m['inventory']['files']}}, members) == ['not_in_tar files/gone.json']))
    old = {'created_utc_epoch': NOW, 'verified': True, 'device_binding': 'fake-binding', 'problems': [],
           'tar': {'sha256': 'T'}, 'files_sha256': {USER: local[USER]},
           'inventory': {'files': [{'path': USER, 'size': 1}]}, 'volatile_files': [{'path': PROG, 'sha256': None}]}
    out.append(('old-format manifest still checks', coverage(old, {USER: local[USER]}) == [] and
                evaluate(old, 'T', 'fake-binding', 600, NOW) == []))
    return out


def main():
    SCRATCH.mkdir(parents=True, exist_ok=True)
    tmp = Path(tempfile.mkdtemp(dir=SCRATCH))
    try:
        results = checks(tmp)
    finally:
        shutil.rmtree(tmp, ignore_errors=True)
    ok = all(passed for _, passed in results)
    print(json.dumps({'app_backup_checks': ok, 'checks': [{'check': n, 'pass': p} for n, p in results]}))
    return 0 if ok else 1


if __name__ == '__main__':
    sys.exit(main())
