"""Host regression for tools/backup-prune.py on a temp fixture: policy (last 10 + newest per UTC day), the 1-hour
guard, newest-never-deleted, skipping of non-backup entries, and the inventory written before deletion.
Usage: python3 -I tools/backup_prune_checks.py"""
import datetime, hashlib, importlib.util, json, shutil, sys, tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SCRATCH = ROOT / 'build/backup-prune-checks-tmp'
spec = importlib.util.spec_from_file_location('backup_prune', ROOT / 'tools/backup-prune.py')
prune = importlib.util.module_from_spec(spec)
spec.loader.exec_module(prune)


def entry(name):
    return {'name': name, 'epoch': prune.backup_epoch(name), 'files': 1, 'bytes': 1024**2,
            'manifest_sha256': 'a' * 64, 'manifest_bytes': 10}


def names_by_action(rows, action):
    return {r['name'] for r in rows if r['action'] == action}


def policy_checks():
    day1 = [f'20260101T1000{i:02d}Z' for i in range(12)]  # 12 backups on one day
    rest = ['20260102T100000Z', '20260103T100000Z']
    rows = prune.plan([entry(n) for n in day1 + rest], now=prune.backup_epoch('20260110T000000Z'))
    deleted = names_by_action(rows, 'delete')
    kept = names_by_action(rows, 'keep')
    # last 10 = day1[4:] + day2 + day3; newest of day1 is day1[11] (inside last 10): only day1[0:4] can go.
    checks = [
        ('same-day older backups beyond last 10 are deleted', deleted == set(day1[:4])),
        ('newest of each day and last 10 are kept', kept == set(day1[4:] + rest)),
        ('newest backup is never deleted', rows[-1]['action'] == 'keep' and rows[-1]['reason'] == 'newest backup'),
    ]
    only_old = prune.plan([entry('20250101T000000Z')], now=prune.backup_epoch('20270101T000000Z'))
    checks.append(('single very old backup is kept as newest', only_old[0]['action'] == 'keep'))
    # 12 newer backups on distinct days: the whole old day-1 pile falls outside last 10 and newest-of-day.
    many = [f'2026011{d}T100000Z' for d in range(10)] + day1
    rows = prune.plan([entry(n) for n in many], now=prune.backup_epoch('20260201T000000Z'))
    checks.append(('older pile beyond last 10 is deleted except its newest of day',
                   names_by_action(rows, 'delete') == set(day1[:-1]) and day1[-1] in names_by_action(rows, 'keep')))
    checks.append(('empty input plans nothing', prune.plan([], now=0) == []))
    return checks


def guard_checks():
    a, b = '20260101T100000Z', '20260101T100100Z'
    tail = [f'2026010{d}T100000Z' for d in range(2, 9)] + [f'2026010{d}T120000Z' for d in range(2, 5)]
    entries = [entry(n) for n in [a, b] + tail]
    young = prune.plan(entries, now=prune.backup_epoch(a) + 600)  # A is 10 minutes old
    old = prune.plan(entries, now=prune.backup_epoch(a) + 7200)  # A is 2 hours old
    a_young = next(r for r in young if r['name'] == a)
    a_old = next(r for r in old if r['name'] == a)
    return [
        ('backup younger than 1 hour is kept', a_young['action'] == 'keep' and a_young['reason'] == 'younger than 1 hour'),
        ('same backup is deleted once older than 1 hour', a_old['action'] == 'delete'),
    ]


def fixture_checks(tmp):
    root, outside = tmp / 'build/backups', tmp / 'outside'
    outside.mkdir(parents=True)
    (outside / 'keep.txt').write_text('outside')
    root.mkdir(parents=True)
    names = [f'2026010{d}T100000Z' for d in range(1, 9)] + ['20260108T110000Z']
    for n in names:
        d = root / n
        d.mkdir()
        (d / 'app-data.tar').write_bytes(b'x' * 100)
        (d / 'manifest.json').write_text(json.dumps({'name': n}))
    (root / 'prune-20260101T000000Z.json').write_text('{}')
    (root / 'notes').mkdir()
    (root / '20261399T999999Z').mkdir()
    (root / '20260102T000000Z').symlink_to(outside, target_is_directory=True)
    entries, skipped = prune.scan(root)
    manifest_hash = hashlib.sha256((root / names[0] / 'manifest.json').read_bytes()).hexdigest()
    first = next(e for e in entries if e['name'] == names[0])
    checks = [
        ('scan finds only backup directories', {e['name'] for e in entries} == set(names)),
        ('non-backup entries are skipped and reported', set(skipped) == {
            'prune-20260101T000000Z.json', 'notes', '20261399T999999Z', '20260102T000000Z'}),
        ('manifest hash recorded from the file', first['manifest_sha256'] == manifest_hash),
    ]
    rows = prune.plan(entries, now=prune.backup_epoch('20270101T000000Z'))
    doomed = names_by_action(rows, 'delete')
    stamp = '20270101T000000Z'
    freed = prune.apply(root, rows, skipped, now=0, stamp=stamp)
    inventory = json.loads((root / f'prune-{stamp}.json').read_text())
    checks += [
        ('inventory lists exactly the deleted directories', {d['name'] for d in inventory['deleted']} == doomed),
        ('inventory keeps manifest hash and size', all(d['manifest_sha256'] and d['manifest_bytes'] == 10
                                                       for d in inventory['deleted'])),
        ('deleted directories are gone', not any((root / n).exists() for n in doomed)),
        ('kept directories remain', all((root / n).is_dir() for n in names if n not in doomed)),
        ('freed bytes match the deleted sizes', freed == sum(d['bytes'] for d in inventory['deleted'])),
        ('nothing outside build/backups changed', (outside / 'keep.txt').read_text() == 'outside'),
    ]
    return checks


def main():
    SCRATCH.mkdir(parents=True, exist_ok=True)
    tmp = Path(tempfile.mkdtemp(dir=SCRATCH))
    try:
        results = policy_checks() + guard_checks() + fixture_checks(tmp)
    finally:
        shutil.rmtree(SCRATCH, ignore_errors=True)
    ok = all(passed for _, passed in results)
    print(json.dumps({'backup_prune_checks': ok, 'checks': [{'check': n, 'pass': p} for n, p in results]}))
    return 0 if ok else 1


if __name__ == '__main__':
    sys.exit(main())
