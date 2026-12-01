"""Backup flow for tools/app-backup.py: idle gate, tar streamed to disk, live re-read, manifest.
The phone is injected: AdbPhone for real use (read only), a fake object in app_backup_checks.py."""
import os, shlex, time
from app_backup_lib import (PKG, adb, die, dumpsys_version, inventory, is_regenerable, is_weight, phone_sha256,
                            private_fd, serial_binding, sha256_file, tar_excludes, write_json_private)
from app_backup_policy import busy_paths, classified, compare, moved_during_stream
from app_backup_tar import read_tar_members

TAR, MANIFEST = 'app-data.tar', 'manifest.json'
IDLE_RETRIES, IDLE_WAIT = 5, 20  # seconds


class AdbPhone:
    def __init__(self, serial):
        self.serial, self.device_binding = serial, serial_binding(serial)

    def inventory(self):
        return inventory(self.serial)

    def stream_tar(self, dirs, fileobj):  # weights excluded by tar_excludes
        adb(self.serial, 'exec-out', shlex.join(['run-as', PKG, 'tar', 'cf', '-', *tar_excludes(), *dirs]), stdout=fileobj)

    def live_hashes(self, names):
        return phone_sha256(self.serial, names)

    def app_version(self):
        return dumpsys_version(self.serial)


def await_idle(phone, sleep, retries=IDLE_RETRIES, wait=IDLE_WAIT):
    """Takes a fresh inventory until no generation path was written within IDLE_SECONDS; refuses after retries."""
    for attempt in range(1, retries + 2):
        inv = phone.inventory()
        busy = busy_paths(inv.mtimes, inv.now)
        if not busy:
            return inv, attempt
        if attempt <= retries:
            sleep(wait)
    die(f'app still writing after {retries} retries, backup refused; stop generation and retry: {", ".join(busy[:5])}')


def take_backup(phone, out, now, sleep=time.sleep, hash_models=False, retries=IDLE_RETRIES, wait=IDLE_WAIT):
    """Streams the tar only while the app is idle, then discards and retries if generation paths moved during the stream."""
    tmp_path, tar_path = out / (TAR + '.tmp'), out / TAR
    for stream_attempt in range(1, retries + 2):
        inv, attempts = await_idle(phone, sleep, retries, wait)
        with private_fd(tmp_path) as f:  # streamed straight to disk
            phone.stream_tar(inv.dirs, f)
        moved = moved_during_stream(inv, phone.inventory())
        if not moved:
            break
        tmp_path.unlink(missing_ok=True)
        if stream_attempt > retries:
            die(f'app kept writing during the backup ({", ".join(moved[:5])}); backup refused, stop generation and retry')
        sleep(wait)
    weights = [(n, s) for n, s in inv.files if is_weight(n)]
    plain = [n for n, _ in inv.files if not is_weight(n) and not is_regenerable(n)]
    os.replace(tmp_path, tar_path)
    local, tar_problems = read_tar_members(tar_path)
    live = phone.live_hashes(plain)  # re-read after the tar: mismatches are judged by compare()
    problems = tar_problems + compare(local, live, plain)
    wh = phone.live_hashes([n for n, _ in weights]) if hash_models else {}
    manifest = {
        'created_utc_epoch': int(now.timestamp()), 'created_utc': now.isoformat(),
        'device_binding': phone.device_binding, 'app': phone.app_version(),
        'idle_gate': {'attempts': attempts, 'wait_seconds': wait}, 'stream_attempts': stream_attempt,
        'inventory': {'dirs': inv.dirs, 'files': [{'path': n, 'size': s} for n, s in inv.files]},
        'excluded_weights': [{'path': n, 'size': s, 'sha256': wh.get(n)} for n, s in weights],
        'excluded_regenerable': [n for n, _ in inv.files if is_regenerable(n)],
        'tar': {'name': TAR, 'bytes': tar_path.stat().st_size, 'sha256': sha256_file(tar_path)},
        'files_sha256': dict(sorted(local.items())), 'volatile_files': classified(local, live),
        'problems': problems, 'verified': not problems,
    }
    write_json_private(out / MANIFEST, manifest)
    return manifest
