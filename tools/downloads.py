"""Repository-local, verified downloads and safe archive extraction."""
import hashlib
import os
from pathlib import Path
import shutil
import stat
import tarfile
import urllib.request
import zipfile


def download(url: str, destination: Path, expected: str, algorithm: str = "sha256") -> None:
    destination.parent.mkdir(parents=True, exist_ok=True)
    if destination.exists() and digest(destination, algorithm) == expected:
        return
    temporary = destination.with_suffix(destination.suffix + ".partial")
    print(f"Downloading {destination.name}", flush=True)
    with urllib.request.urlopen(url, timeout=60) as response, temporary.open("wb") as stream:
        shutil.copyfileobj(response, stream)
    if digest(temporary, algorithm) != expected:
        temporary.unlink()
        raise ValueError(f"Checksum mismatch: {destination.name}")
    temporary.replace(destination)


def digest(path: Path, algorithm: str = "sha256") -> str:
    checksum = hashlib.new(algorithm)
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            checksum.update(block)
    return checksum.hexdigest()


def extract(archive: Path, destination: Path) -> None:
    destination.mkdir(parents=True, exist_ok=True)
    if archive.name.endswith(".zip"):
        with zipfile.ZipFile(archive) as source:
            for entry in source.infolist():
                target = (destination / entry.filename).resolve()
                if not target.is_relative_to(destination.resolve()):
                    raise ValueError("Archive path escapes destination")
                if stat.S_ISLNK(entry.external_attr >> 16):
                    link = source.read(entry).decode()
                    resolved = (target.parent / link).resolve()
                    if not resolved.is_relative_to(destination.resolve()):
                        raise ValueError("Archive symlink escapes destination")
                    target.parent.mkdir(parents=True, exist_ok=True)
                    if not target.is_symlink():
                        os.symlink(link, target)
                    continue
                source.extract(entry, destination)
                mode = entry.external_attr >> 16
                if mode and target.is_file():
                    target.chmod(mode & 0o777)
    else:
        with tarfile.open(archive) as source:
            source.extractall(destination, filter="data")
