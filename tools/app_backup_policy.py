"""Which app files may change while the app runs, and how a backup is judged. The stored tar bytes are the truth."""
from app_backup_lib import is_regenerable, is_weight

# Written by the app during chat/generation (paths from the NodeRuntime data directories).
APP_WRITTEN = ('files/workspace/', 'files/conversations/', 'files/activity/', 'files/prompt-cache/', 'files/tuning/')
# Download progress journal (ModelDownload.kt), rewritten by the download service.
VOLATILE = ('files/models/download.json',)
IDLE_SECONDS = 15  # a generation-time write this recent means the app is busy


def is_app_written(name):
    return name.startswith(APP_WRITTEN) or name in VOLATILE


def busy_paths(mtimes, now):
    """Recent writes under the generation paths. Download progress is not a busy signal: downloads can run for hours."""
    return sorted(n for n, t in mtimes.items() if n.startswith(APP_WRITTEN) and 0 <= now - t < IDLE_SECONDS)


def moved_during_stream(before, after):
    """Generation paths written, created or removed between the pre-stream and post-stream inventories, or busy after it.
    Other app files are judged by their hashes (compare); their change alone does not restart the stream."""
    def moved(name):
        old, new = before.mtimes.get(name), after.mtimes.get(name)
        return old != new or (new is not None and new >= before.now)
    names = {n for n in set(before.mtimes) | set(after.mtimes) if n.startswith(APP_WRITTEN)}
    return sorted({n for n in names if moved(n)} | set(busy_paths(after.mtimes, after.now)))


def compare(local, phone, plain):
    """local: sha256 of each tar member; phone: live re-read after the tar; plain: inventoried non-weight files.
    Mismatches on app-written paths are classified (see classified), not failures. Everything else must match."""
    problems = [f'missing_in_tar {n}' for n in plain if n not in local]
    problems += [f'hash_mismatch {n}' for n in plain if n in local and not is_app_written(n) and phone.get(n) != local[n]]
    problems += [f'unexpected_in_tar {n}' for n in local if n not in plain and (is_weight(n) or is_regenerable(n) or not is_app_written(n))]
    return problems


def classified(local, phone):
    """App-written files in the tar or on the phone, with whether the live copy differs from the stored one."""
    return [{'path': n, 'sha256': local.get(n), 'phone_sha256_after_backup': phone.get(n),
             'changed_during_backup': phone.get(n) != local.get(n)}
            for n in sorted(set(local) | set(phone)) if is_app_written(n) and (n in local or n in phone)]


def coverage(manifest, tar_members):
    """Re-derives from the tar itself: its members equal the recorded hashes, and every inventoried file is in it."""
    recorded = manifest.get('files_sha256') or {}
    reasons = [] if tar_members == recorded else ['tar members do not match manifest files_sha256']
    plain = [f['path'] for f in (manifest.get('inventory') or {}).get('files', [])
             if not is_weight(f['path']) and not is_regenerable(f['path'])]
    return reasons + [f'not_in_tar {n}' for n in plain if n not in tar_members]


def evaluate(m, tar_digest, binding, max_age, now):
    age = now - m.get('created_utc_epoch', 0)
    checks = [(m.get('verified') is True, 'manifest not verified'),
              (0 <= age <= max_age, f'age {int(age)}s not within 0..{max_age}s'),
              (bool(binding) and m.get('device_binding') == binding, 'not bound to the connected phone'),
              ((m.get('tar') or {}).get('sha256') == tar_digest, 'tar sha256 does not match manifest')]
    return [reason for ok, reason in checks if not ok]
