"""Fetch the pinned Khronos OpenCL headers and ICD loader (Apache-2.0) into .tools/opencl; versions come from tools/ci/pins.env."""
from pathlib import Path
from bootstrap_pins import load_pins
from downloads import download, extract

ROOT = Path(__file__).resolve().parents[1]
PINS = load_pins(ROOT / "tools/ci/pins.env")
for repository, key in (("OpenCL-Headers", "OPENCL_HEADERS_SHA256"), ("OpenCL-ICD-Loader", "OPENCL_ICD_LOADER_SHA256")):
    version = PINS["OPENCL_VERSION"]
    archive = ROOT / ".tools/archives" / f"{repository}-{version}.tar.gz"
    download(f"https://github.com/KhronosGroup/{repository}/archive/refs/tags/{version}.tar.gz", archive, PINS[key])
    if not (ROOT / ".tools/opencl" / f"{repository}-{version.lstrip('v')}").is_dir():
        extract(archive, ROOT / ".tools/opencl")
