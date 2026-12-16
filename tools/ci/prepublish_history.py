"""Enumerates the blobs reachable from any git ref, for the scanner's --history mode.

Each blob is yielded once, under the first path git reports for it. Blobs above the size limit are skipped, as the
committable-tree scan skips them. Reading is streamed through `git cat-file --batch`, so memory stays bounded by one blob.
"""
import subprocess
import threading
from collections.abc import Iterator
from pathlib import Path


def _git(root: Path, *args: str, stdin: bytes | None = None) -> bytes:
    completed = subprocess.run(["git", "-C", str(root), *args], input=stdin, capture_output=True, check=True)
    return completed.stdout


def _reachable_objects(root: Path) -> list[tuple[str, str]]:
    """(object id, first path) for every object reachable from any ref; an object without a path reports its id."""
    listing = _git(root, "rev-list", "--all", "--objects").decode("utf-8", errors="surrogateescape")
    objects: list[tuple[str, str]] = []
    for line in listing.splitlines():
        sha, _, path = line.partition(" ")
        objects.append((sha, path or sha))
    return objects


def _blob_headers(root: Path, shas: list[str]) -> list[tuple[str, int]]:
    """(type, size) for each object id, in order."""
    stdin = "".join(f"{sha}\n" for sha in shas).encode("ascii")
    output = _git(root, "cat-file", "--batch-check=%(objecttype) %(objectsize)", stdin=stdin).decode("ascii")
    headers: list[tuple[str, int]] = []
    for line in output.splitlines():
        kind, _, size = line.partition(" ")
        headers.append((kind, int(size)))
    return headers


def history_blobs(root: Path, max_bytes: int) -> Iterator[tuple[str, bytes]]:
    """Yields (first path, content) for each blob reachable from any ref whose size is at most max_bytes."""
    objects = _reachable_objects(root)
    headers = _blob_headers(root, [sha for sha, _ in objects])
    wanted = [(sha, path) for (sha, path), (kind, size) in zip(objects, headers)
              if kind == "blob" and size <= max_bytes]
    if not wanted:
        return
    process = subprocess.Popen(["git", "-C", str(root), "cat-file", "--batch"],
                               stdin=subprocess.PIPE, stdout=subprocess.PIPE)
    assert process.stdin is not None and process.stdout is not None

    def feed() -> None:
        assert process.stdin is not None
        try:
            for sha, _ in wanted:
                process.stdin.write(f"{sha}\n".encode("ascii"))
            process.stdin.flush()
        finally:
            process.stdin.close()

    writer = threading.Thread(target=feed, daemon=True)
    writer.start()
    try:
        for _, path in wanted:
            header = process.stdout.readline().decode("ascii", errors="replace").split()
            if len(header) != 3 or header[1] != "blob":
                raise RuntimeError("git cat-file returned an unexpected header; history scan aborted")
            size = int(header[2])
            content = process.stdout.read(size)
            process.stdout.read(1)  # the newline that git appends after each object
            yield path.replace("\\", "/"), content
    finally:
        writer.join()
        process.stdout.close()
        if process.wait() != 0:
            raise RuntimeError("git cat-file failed; history scan aborted")
