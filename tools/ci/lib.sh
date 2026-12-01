#!/usr/bin/env bash
# Shared helpers for CI scripts: sourced, never executed directly.
# fetch_verified URL DESTINATION SHA256 downloads once into DESTINATION and checks its digest.
# A file that already matches is kept; a mismatch deletes the partial file and fails.
fetch_verified() {
  local url="$1" destination="$2" expected="$3"
  mkdir -p "$(dirname "$destination")"
  if [[ -f "$destination" ]] && echo "$expected  $destination" | sha256sum -c --status; then
    echo "Verified (cached): $(basename "$destination")"
    return 0
  fi
  echo "Downloading: $(basename "$destination")"
  curl --fail --location --retry 3 --connect-timeout 30 --silent --show-error \
    --output "$destination.partial" "$url"
  if ! echo "$expected  $destination.partial" | sha256sum -c --status; then
    rm -f "$destination.partial"
    echo "Checksum mismatch for $(basename "$destination"), expected $expected" >&2
    return 1
  fi
  mv -f "$destination.partial" "$destination"
  echo "Verified: $(basename "$destination")"
}

# require_command NAME fails with an actionable message when a host tool is missing.
require_command() {
  command -v "$1" >/dev/null 2>&1 || { echo "Missing host command: $1" >&2; return 1; }
}
