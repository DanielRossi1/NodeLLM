#!/usr/bin/env bash
# Local pre-publish audit: lists the files a commit would contain and scans them for secrets and personal data.
# Writes build/prepublish-scan/prepublish-scan.md. Prints file:line and finding type only, never the matched text.
set -euo pipefail
cd "$(dirname "$0")/../.."
mkdir -p build/prepublish-scan
python3 -I tools/ci/prepublish_scan.py "$PWD" build/prepublish-scan/prepublish-scan.md
