#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
source tools/compiler-env.sh
compile_workspace
exec java -Djava.io.tmpdir="$TMPDIR" -cp "$runtime_classpath" nodellm.host.DevServerKt "$@"
