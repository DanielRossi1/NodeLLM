"""Download a revision-pinned GGUF and verify official LFS metadata in this workspace."""
import argparse
import json
from pathlib import Path
import urllib.parse
import urllib.request
from downloads import download

ROOT = Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repository", required=True)
    parser.add_argument("--revision", required=True)
    parser.add_argument("--file", required=True)
    parser.add_argument("--directory", type=Path, required=True)
    parser.add_argument("--precision", required=True)
    args = parser.parse_args()
    directory = args.directory.resolve()
    if not directory.is_relative_to(ROOT) or Path(args.file).name != args.file or not args.file.endswith(".gguf"):
        parser.error("Destination must be inside this repository and file must be a GGUF basename")
    repository = urllib.parse.quote(args.repository, safe="/")
    revision = urllib.parse.quote(args.revision, safe="")
    with urllib.request.urlopen(f"https://huggingface.co/api/models/{repository}/revision/{revision}?blobs=true", timeout=30) as response:
        metadata = json.load(response)
    if metadata["sha"] != args.revision:
        parser.error("Use an exact immutable model revision")
    entry = next((file for file in metadata["siblings"] if file["rfilename"] == args.file), None)
    if not entry or "sha256" not in entry.get("lfs", {}):
        parser.error("GGUF is missing or does not publish an LFS SHA-256")
    checksum = entry["lfs"]["sha256"]
    url = f"https://huggingface.co/{repository}/resolve/{revision}/{urllib.parse.quote(args.file)}"
    path = directory / args.file
    download(url, path, checksum)
    if path.stat().st_size != entry["size"]:
        raise ValueError("Model size differs from pinned metadata")
    manifest = {"repository": args.repository, "revision": args.revision, "file": args.file,
                "sha256": checksum, "bytes": path.stat().st_size, "precision": args.precision,
                "license": metadata.get("cardData", {}).get("license", "unspecified"),
                "source": url, "purpose": "Downloaded model; quality and target performance require validation"}
    partial = directory / "manifest.json.partial"
    partial.write_text(json.dumps(manifest, indent=2) + "\n")
    partial.replace(directory / "manifest.json")
    print(json.dumps(manifest, indent=2), flush=True)


if __name__ == "__main__":
    main()
