"""Retention for build/backups/: keep the last 10 backups plus the newest backup of each UTC day; delete the rest.
Never touches anything outside build/backups/, never deletes the newest backup or one younger than 1 hour.
  python3 -I tools/backup-prune.py           dry run: prints keep/delete lists and sizes, changes nothing
  python3 -I tools/backup-prune.py --apply   writes build/backups/prune-<UTC>.json first, then deletes"""
import argparse, datetime, hashlib, os, re, shutil, sys, time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))  # -I drops the script dir from sys.path
from app_backup_lib import ROOT, die, write_json_private  # noqa: E402

BACKUPS = ROOT / 'build/backups'
NAME = re.compile(r'(\d{4})(\d{2})(\d{2})T(\d{2})(\d{2})(\d{2})Z')
KEEP_LAST, MIN_AGE = 10, 3600
GIB = 1024**3


def backup_epoch(name):
    m = NAME.fullmatch(name)
    if not m:
        return None
    try:
        return int(datetime.datetime(*map(int, m.groups()), tzinfo=datetime.timezone.utc).timestamp())
    except ValueError:
        return None


def utc_day(epoch):
    return datetime.datetime.fromtimestamp(epoch, datetime.timezone.utc).date().isoformat()


def plan(entries, now):
    """entries: dicts with 'name' and 'epoch'. Returns them ordered oldest first, each with 'action' and 'reason'."""
    ordered = sorted(entries, key=lambda e: (e['epoch'], e['name']))
    newest_of_day = {utc_day(e['epoch']): e['name'] for e in ordered}  # ordered, so the last write wins
    last = {e['name'] for e in ordered[-KEEP_LAST:]}
    rows = []
    for e in ordered:
        day = utc_day(e['epoch'])
        if e['name'] == ordered[-1]['name']:
            reason = 'newest backup'
        elif now - e['epoch'] < MIN_AGE:
            reason = 'younger than 1 hour'
        elif e['name'] in last:
            reason = f'in last {KEEP_LAST}'
        elif newest_of_day[day] == e['name']:
            reason = f'newest of UTC day {day}'
        else:
            reason = 'outside last 10 and not newest of its UTC day'
        rows.append({**e, 'action': 'delete' if reason.startswith('outside') else 'keep', 'reason': reason})
    return rows


def tree_stats(path):
    files, size = 0, 0
    for root, _, names in os.walk(path, followlinks=False):
        for n in names:
            files += 1
            size += os.lstat(os.path.join(root, n)).st_size
    return files, size


def scan(root):
    entries, skipped = [], []
    for p in sorted(root.iterdir()):
        epoch = backup_epoch(p.name) if p.is_dir() and not p.is_symlink() else None
        if epoch is None:  # files (e.g. prune inventories), symlinks and other names are never candidates
            skipped.append(p.name)
            continue
        manifest = p / 'manifest.json'
        has_manifest = manifest.is_file() and not manifest.is_symlink()
        files, size = tree_stats(p)
        entries.append({'name': p.name, 'epoch': epoch, 'files': files, 'bytes': size,
                        'manifest_sha256': hashlib.sha256(manifest.read_bytes()).hexdigest() if has_manifest else None,
                        'manifest_bytes': manifest.stat().st_size if has_manifest else None})
    return entries, skipped


def apply(root, rows, skipped, now, stamp):
    deleted = [r for r in rows if r['action'] == 'delete']
    inventory = {'created_utc': stamp, 'policy': f'last {KEEP_LAST} + newest per UTC day, guard {MIN_AGE}s',
                 'kept': sum(r['action'] == 'keep' for r in rows), 'skipped_non_backup': skipped,
                 'deleted': [{k: r[k] for k in ('name', 'epoch', 'files', 'bytes', 'manifest_sha256',
                                                'manifest_bytes', 'reason')} for r in deleted]}
    write_json_private(root / f'prune-{stamp}.json', inventory)  # inventory is durable before any unlink
    for r in deleted:
        target = root / r['name']
        if target.is_symlink() or not target.is_dir() or target.resolve().parent != root.resolve():
            die(f'refusing to delete {r["name"]}: not a plain directory inside build/backups')
        shutil.rmtree(target)
    return sum(r['bytes'] for r in deleted)


def print_report(rows, skipped):
    for label, action in (('KEEP', 'keep'), ('DELETE', 'delete')):
        group = [r for r in rows if r['action'] == action]
        print(f'{label} ({len(group)}, {sum(r["bytes"] for r in group) / GIB:.2f} GiB):')
        for r in group:
            print(f'  {r["name"]}  {r["bytes"] / GIB:.3f} GiB  {r["reason"]}')
    if skipped:
        print(f'SKIPPED non-backup entries ({len(skipped)}): {", ".join(skipped)}')


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument('--apply', action='store_true', help='delete the listed backups (default: dry run)')
    a = p.parse_args()
    if not BACKUPS.is_dir():
        die(f'no backup directory at {BACKUPS}')
    now = time.time()
    entries, skipped = scan(BACKUPS)
    rows = plan(entries, now)
    print_report(rows, skipped)
    if not a.apply:
        print('DRY RUN: nothing deleted; rerun with --apply')
        return 0
    stamp = datetime.datetime.fromtimestamp(now, datetime.timezone.utc).strftime('%Y%m%dT%H%M%SZ')
    freed = apply(BACKUPS, rows, skipped, now, stamp)
    print(f'APPLIED: deleted {sum(r["action"] == "delete" for r in rows)}, freed {freed / GIB:.2f} GiB; '
          f'inventory build/backups/prune-{stamp}.json')
    return 0


if __name__ == '__main__':
    sys.exit(main())
