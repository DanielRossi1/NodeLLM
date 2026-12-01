"""Phone access for tools/app-backup.py (read only: run-as tar/find/stat/sha256sum, dumpsys) and sha256 helpers."""
import hashlib, json, os, re, shlex, subprocess, sys
from pathlib import Path
from typing import NamedTuple

ROOT = Path(__file__).resolve().parents[1]
ADB = str(ROOT / '.tools/android-sdk/platform-tools/adb')
PKG, DIRS, WEIGHTS = 'nodellm.android', ['files', 'shared_prefs', 'databases'], ('.gguf', '.part', '.partial')
# Regenerable prefix cache (native/prefix-snapshot-file.cpp, PrefixSignatureFiles.kt): a missing file is a plain cache miss.
CACHE_DIR, CACHE_SUFFIXES = 'files/prompt-cache/', ('.nlpc', '.signature')
# One phone call: its clock ("T"), directories ("D") and files ("F size mtime name"), so mtimes share the phone clock.
FIND = ('echo "T $(date +%s)"; for d in ' + ' '.join(DIRS) + r'; do if [ -d "$d" ]; then echo "D $d"; '
        r'find "$d" -type f -exec stat -c "F %s %Y %n" {} \; ; fi; done')


class Inventory(NamedTuple):
    dirs: list
    files: list   # (name, size)
    mtimes: dict  # name -> epoch seconds, phone clock
    now: int      # phone clock read in the same call


def die(msg):
    sys.stderr.write(f'app-backup: {msg}\n')
    raise SystemExit(1)


def is_weight(name):  # model weights and interrupted model downloads: never in the tar, recorded by path/size
    return name.endswith(WEIGHTS)


def is_regenerable(name):  # never in the tar, never in the coverage check; the app rebuilds them
    return name.startswith(CACHE_DIR) and name.endswith(CACHE_SUFFIXES)


def tar_excludes():
    return [f'--exclude=*{suffix}' for suffix in WEIGHTS] + [f'--exclude={CACHE_DIR}*{suffix}' for suffix in CACHE_SUFFIXES]


def sha256_file(path):
    with open(path, 'rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()


def serial_binding(serial):
    return hashlib.sha256(serial.encode()).hexdigest()


def private_fd(path):
    return os.fdopen(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), 'wb')


def adb(serial, *args, stdout=None):
    res = subprocess.run([ADB] + (['-s', serial] if serial else []) + list(args),
                         stdout=stdout or subprocess.PIPE, stderr=subprocess.PIPE)
    if res.returncode:
        err = res.stderr.decode(errors='replace').replace(serial or '\0', '<serial>')  # serial never printed
        die(f'adb {args[0]} failed with exit {res.returncode}: {err.strip()[:300]}')
    return res.stdout


def connected_serials():
    lines = adb(None, 'devices').decode(errors='replace').splitlines()[1:]
    return [p[0] for p in (ln.split() for ln in lines) if len(p) >= 2 and p[1] == 'device']


def only_device():
    serials = connected_serials()
    if len(serials) != 1:
        die(f'need exactly one phone in state "device", found {len(serials)}; authorize USB debugging')
    return serials[0]


def run_as_sh(serial, script):
    return adb(serial, 'shell', shlex.join(['run-as', PKG, 'sh', '-c', script])).decode(errors='replace')


def inventory(serial):
    dirs, files, mtimes, now = [], [], {}, 0
    for line in run_as_sh(serial, FIND).splitlines():
        kind, _, rest = line.partition(' ')
        if kind == 'T':
            now = int(rest)
        elif kind == 'D':
            dirs.append(rest)
        elif kind == 'F':
            size, mtime, name = rest.split(' ', 2)
            files.append((name, int(size)))
            mtimes[name] = int(mtime)
    if not dirs:
        die('no app data directories found on the phone')
    return Inventory(dirs, files, mtimes, now)


def phone_sha256(serial, names):
    out = {}
    for i in range(0, len(names), 40):
        for line in run_as_sh(serial, shlex.join(['sha256sum', *names[i:i + 40]]) + ' || true').splitlines():
            digest, _, name = line.partition('  ')
            if re.fullmatch(r'[0-9a-f]{64}', digest) and name:
                out[name] = digest
    return out


def dumpsys_version(serial):
    text = adb(serial, 'shell', 'dumpsys', 'package', PKG).decode(errors='replace')
    code, name = re.search(r'versionCode=(\d+)', text), re.search(r'versionName=(\S+)', text)
    return {'versionName': name and name.group(1), 'versionCode': code and int(code.group(1))}


def write_json_private(path, data):  # atomic: tmp file, fsync, then replace
    tmp = path.with_name(path.name + '.tmp')
    with private_fd(tmp) as f:
        f.write((json.dumps(data, indent=2) + '\n').encode())
        f.flush()
        os.fsync(f.fileno())
    os.replace(tmp, path)
