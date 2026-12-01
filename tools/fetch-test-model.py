"""Pinned official text model used only for reproducible on-device smoke tests."""
import json
from pathlib import Path
from downloads import download

ROOT = Path(__file__).resolve().parents[1]
REPOSITORY = "Qwen/Qwen3-0.6B-GGUF"
REVISION = "23749fefcc72300e3a2ad315e1317431b06b590a"
NAME = "Qwen3-0.6B-Q8_0.gguf"
SHA256 = "9465e63a22add5354d9bb4b99e90117043c7124007664907259bd16d043bb031"
directory = ROOT / "build" / "models"
download(f"https://huggingface.co/{REPOSITORY}/resolve/{REVISION}/{NAME}", directory / NAME, SHA256)
manifest = {"repository": REPOSITORY, "revision": REVISION, "file": NAME, "sha256": SHA256,
            "bytes": (directory / NAME).stat().st_size, "precision": "GGUF Q8_0", "license": "Apache-2.0",
            "purpose": "Text inference smoke test, not a validated quality or speed benchmark"}
temporary = directory / "manifest.json.partial"
temporary.write_text(json.dumps(manifest, indent=2) + "\n")
temporary.replace(directory / "manifest.json")
print("Test model verified")
