"""Strict reading of the backup tar (read only, never extracted). A stream that a clean tar would not produce is a problem:
bytes after the end-of-archive marker (for example stderr text merged into the stream), or a tar read error."""
import hashlib, tarfile
from pathlib import Path

BLOCK, END_MARKER = 512, 1024  # two zero blocks; GNU tar then pads the archive to a 10240-byte record


def read_tar_members(path):
    """Returns ({member name: sha256} for regular files, problems). Problems mean the archive must not be trusted."""
    members, problems, end = {}, [], 0
    try:
        with tarfile.open(path, 'r:') as tf:
            for member in tf:
                if member.isfile():
                    members[member.name] = hashlib.file_digest(tf.extractfile(member), 'sha256').hexdigest()
                end = member.offset_data + -(-member.size // BLOCK) * BLOCK
    except (tarfile.TarError, OSError, EOFError) as exc:
        return members, [f'tar read error: {type(exc).__name__}: {str(exc)[:120]}']
    with open(path, 'rb') as f:
        f.seek(end)
        tail = f.read()
    if len(tail) < END_MARKER or tail.strip(b'\0'):
        problems.append('tar has data after the end-of-archive marker')
    return members, problems
