"""Fresh, verified backup of NodeLLM app data; the phone is only read (run-as tar/find/stat/sha256sum, dumpsys).
Generation paths (workspace, conversations, activity, prompt-cache) may change during a backup: their stored tar bytes
are verified and the live re-read is recorded as "changed_during_backup". Idle gate: retries while the app is writing.
  python3 -I tools/app-backup.py [--hash-models] [--idle-retries N]   create build/backups/<UTC>/
  python3 -I tools/app-backup.py --check DIR [--max-age 600]
  python3 -I tools/app-backup.py --restore DIR       print restore commands only, never run them
  python3 -I tools/app-backup.py --self-test"""
import argparse, datetime, json, shlex, shutil, subprocess, sys, tarfile, tempfile, time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))  # -I drops the script dir from sys.path
from app_backup_lib import (ADB, PKG, ROOT, connected_serials, die, only_device, sha256_file,  # noqa: E402
                            serial_binding, write_json_private, is_weight, tar_excludes)
from app_backup_flow import AdbPhone, IDLE_RETRIES, MANIFEST, TAR, take_backup  # noqa: E402
from app_backup_policy import compare, coverage, evaluate  # noqa: E402
from app_backup_tar import read_tar_members  # noqa: E402

BACKUPS, SCRATCH = ROOT / 'build/backups', ROOT / 'build/tmp/app-backup'
MIN_FREE = 2 * 1024**3


def backup(hash_models, retries):
    serial = only_device()
    BACKUPS.mkdir(parents=True, exist_ok=True)
    free = shutil.disk_usage(BACKUPS).free
    if free < MIN_FREE:
        die(f'refusing: {free / 1024**3:.1f} GiB free, at least 2 GiB required')
    now = datetime.datetime.now(datetime.timezone.utc)
    out = BACKUPS / now.strftime('%Y%m%dT%H%M%SZ')
    out.mkdir(mode=0o700, exist_ok=False)
    try:
        m = take_backup(AdbPhone(serial), out, now, time.sleep, hash_models, retries)
    except SystemExit:
        shutil.rmtree(out, ignore_errors=True)  # refused or failed: no half backup left behind
        raise
    print(json.dumps({'backup': str(out.relative_to(ROOT)), 'verified': m['verified'], 'tar_bytes': m['tar']['bytes'],
                      'files': len(m['files_sha256']), 'problems': m['problems'], 'idle_attempts': m['idle_gate']['attempts'],
                      'classified': [c['path'] for c in m['volatile_files']]}))
    return 0 if m['verified'] else 2


def check(folder, max_age):
    serials = connected_serials()
    binding = serial_binding(serials[0]) if len(serials) == 1 else ''
    reasons = [] if len(serials) == 1 else [f'{len(serials)} phones in state device (need 1)']
    manifest, digest, members, tar_problems = {}, '', None, []
    try:
        manifest = json.loads((folder / MANIFEST).read_text())
        digest = sha256_file(folder / TAR)
        members, tar_problems = read_tar_members(folder / TAR)
    except (OSError, ValueError) as exc:
        reasons.append(f'unreadable backup: {type(exc).__name__}')
    reasons += tar_problems + evaluate(manifest, digest, binding, max_age, time.time())
    if members is not None:
        reasons += coverage(manifest, members)
    classified = [{'path': c['path'], 'changed_during_backup': c.get('changed_during_backup')}
                  for c in manifest.get('volatile_files', [])]
    print(json.dumps({'ok': not reasons, 'backup': folder.name, 'reasons': reasons, 'classified': classified}))
    return 0 if not reasons else 1


def restore(folder):
    try:
        m = json.loads((folder / MANIFEST).read_text())
    except (OSError, ValueError) as exc:
        die(f'cannot read manifest in {folder.name}: {type(exc).__name__}')
    print('# Printed only, nothing is executed. Run --check first; restoring is manual.')
    if m.get('verified') is not True:
        print('# WARNING: manifest is not verified; do not restore from this backup.')
    print('# 1. Close NodeLLM on the phone; make sure no download is running.')
    print('# 2. Replace SERIAL with the target phone serial from `adb devices` (untested on device):')
    print(f'cat {shlex.quote(str((folder / TAR).resolve()))} | {shlex.quote(ADB)} -s SERIAL '
          f'shell run-as {PKG} tar xf - -C .')
    print('# Excluded weights are not in the tar and are not restored by this command:')
    for w in m.get('excluded_weights', []):
        print(f"#   {w['path']} ({w['size']} bytes)")
    return 0


def self_test():
    SCRATCH.mkdir(parents=True, exist_ok=True)
    tmp = Path(tempfile.mkdtemp(dir=SCRATCH))
    try:
        (tmp / 'files').mkdir()
        (tmp / 'files/a.json').write_text('{"x":1}')
        (tmp / 'files/model.gguf').write_bytes(b'w')
        with tarfile.open(tmp / TAR, 'w') as tf:
            tf.add(tmp / 'files/a.json', arcname='files/a.json')
        local, tar_problems = read_tar_members(tmp / TAR)
        plain = ['files/a.json']
        dirty = tmp / 'dirty.tar'
        dirty.write_bytes((tmp / TAR).read_bytes() + b'tar: had errors\nSkipping to next header\n')
        cache = tmp / 'cache-fixture'
        (cache / 'files/prompt-cache').mkdir(parents=True)
        (cache / 'files/prompt-cache/p.nlpc').write_bytes(b'kv')
        (cache / 'files/prompt-cache/p.work.signature').write_text('s')
        (cache / 'files/a.json').write_text('{}')
        excluded = subprocess.run(['tar', 'cf', '-', *tar_excludes(), 'files'], cwd=cache, capture_output=True, check=True).stdout
        (tmp / 'cache.tar').write_bytes(excluded)
        cache_members = read_tar_members(tmp / 'cache.tar')[0]
        good = {'files/a.json': sha256_file(tmp / 'files/a.json')}
        m, now = {'verified': True, 'created_utc_epoch': 999_900, 'device_binding': 'b', 'tar': {'sha256': 'T'}}, 1_000_000
        write_json_private(tmp / 'm.json', m)
        results = [
            ('clean tar matches phone', compare(local, good, plain) == []),
            ('tampered phone hash detected', compare(local, {plain[0]: '0' * 64}, plain) == [f'hash_mismatch {plain[0]}']),
            ('weight leak detected', compare({**local, 'files/model.gguf': 'x'}, good, plain) == ['unexpected_in_tar files/model.gguf']),
            ('fresh bound backup passes', evaluate(m, 'T', 'b', 600, now) == []),
            ('stale backup refused', len(evaluate(m, 'T', 'b', 60, now)) == 1),
            ('other device refused', len(evaluate(m, 'T', 'c', 600, now)) == 1),
            ('unverified refused', len(evaluate({**m, 'verified': False}, 'T', 'b', 600, now)) == 1),
            ('private manifest mode 0600', (tmp / 'm.json').stat().st_mode & 0o777 == 0o600),
            ('partial download is a weight', is_weight('files/models/model-x.gguf.partial') and is_weight('files/x.part')),
            ('plain files are not weights', not is_weight('files/a.json') and not is_weight('files/partial.txt')),
            ('partial downloads excluded from tar', '--exclude=*.partial' in tar_excludes()),
            ('clean tar has no read problems', tar_problems == []),
            ('bytes after end-of-archive refused', read_tar_members(dirty)[1] == [
                'tar has data after the end-of-archive marker']),
            ('garbage tar refused', read_tar_members(tmp / 'm.json')[1] != []),
            ('prompt-cache excluded by tar flags, app files kept', sorted(cache_members) == ['files/a.json']),
        ]
    finally:
        shutil.rmtree(tmp, ignore_errors=True)
    ok = all(passed for _, passed in results)
    print(json.dumps({'self_test': ok, 'checks': [{'check': n, 'pass': p} for n, p in results]}))
    return 0 if ok else 1


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument('--hash-models', action='store_true', help='record phone-side sha256 of weights (never pulled)')
    p.add_argument('--idle-retries', type=int, default=IDLE_RETRIES, metavar='N',
                   help='wait 20 s and retry up to N times while generation is writing (default 5)')
    p.add_argument('--check', type=Path, metavar='DIR')
    p.add_argument('--max-age', type=int, default=600, metavar='SECONDS')
    p.add_argument('--restore', type=Path, metavar='DIR')
    p.add_argument('--self-test', action='store_true')
    a = p.parse_args()
    if a.self_test:
        return self_test()
    if a.restore:
        return restore(a.restore)
    if a.check:
        return check(a.check, a.max_age)
    return backup(a.hash_models, a.idle_retries)


if __name__ == '__main__':
    sys.exit(main())
