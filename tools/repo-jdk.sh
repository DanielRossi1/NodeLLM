#!/usr/bin/env bash
# Source from repository scripts: use the repository JDK (.tools/jdk) for every java/kotlin call.
# The host system Java may be newer than Kotlin 1.9 supports, so the repository JDK must come first.
# Without .tools/jdk this is a no-op and the caller's environment is kept.
repo_jdk_root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
if [ -x "$repo_jdk_root/.tools/jdk/bin/java" ]; then
  export JAVA_HOME="${NODELLM_JAVA_HOME:-$repo_jdk_root/.tools/jdk}"
  export PATH="$JAVA_HOME/bin:$PATH"
fi
