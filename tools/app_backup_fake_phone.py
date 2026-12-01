"""Fake phone for tools/app_backup_checks.py: no adb. Inventories, tar streams and live re-reads come from memory."""
import hashlib, io, tarfile
from app_backup_lib import Inventory, is_weight

NOW = 1_700_000_000


def sha(data):
    return hashlib.sha256(data).hexdigest()


class FakePhone:
    """`files` is what the tar captures; `live` is what a re-read sees afterwards. `busy` holds one mtime override dict
    per inventory call (missing entries mean quiet, the default is an hour old). `tar_omits` drops inventoried files from
    the tar; `tail` is appended after the tar, as a merged error text would be."""
    device_binding = 'fake-binding'

    def __init__(self, files, live=None, busy=(), tar_omits=(), tail=b''):
        self.files, self.live = files, dict(files) if live is None else live
        self.busy, self.tar_omits, self.tail = list(busy), set(tar_omits), tail

    def inventory(self):
        mtimes = {n: NOW - 3600 for n in self.files}
        mtimes.update(self.busy.pop(0) if self.busy else {})
        return Inventory(['files', 'shared_prefs'], [(n, len(b)) for n, b in self.files.items()], mtimes, NOW)

    def stream_tar(self, dirs, fileobj):
        with tarfile.open(fileobj=fileobj, mode='w') as tf:
            for name, data in self.files.items():
                if is_weight(name) or name in self.tar_omits:
                    continue
                info = tarfile.TarInfo(name)
                info.size = len(data)
                tf.addfile(info, io.BytesIO(data))
        fileobj.write(self.tail)

    def live_hashes(self, names):
        return {n: sha(self.live[n]) for n in names if n in self.live}

    def app_version(self):
        return {'versionName': 'fake', 'versionCode': 0}
