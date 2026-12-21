#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
trap 'echo "CHECK_EXIT=$?"' EXIT
source tools/repo-jdk.sh
# Prefer the portable Node in the repository (see .tools/node/PROVENANCE.txt); otherwise fall back to PATH node.
if [ -x "$PWD/.tools/node/bin/node" ]; then export PATH="$PWD/.tools/node/bin:$PATH"; fi
source tools/compiler-env.sh
python3 tools/idle_checks.py
python3 -I tools/stt_wer_eval.py --selfcheck
python3 tools/android_debug_surface_checks.py
python3 tools/cdp_checks.py
python3 tools/hybrid_report_checks.py
# Node 18 host checks need the browser-standard Web Crypto API used by secure HTTPS pages.
export NODE_OPTIONS="${NODE_OPTIONS:-} --experimental-global-webcrypto"
compile_workspace
# Kotlin host checks: one main class per line in tools/kotlin-checks.txt, run in parallel (see tools/kotlin-checks-run.sh).
source tools/kotlin-checks-run.sh
run_kotlin_checks
# Prefix invariance: the MiniCPM5 templates render the same system prefix for warm-up, SHORT and STANDARD turns.
python3 tools/prefix_invariance_checks.py "$runtime_classpath"
# Hybrid KV header/API checks write their own GGUF fixtures into a fresh directory; full JSON stays in the log.
hybrid_dir=$(mktemp -d "$TMPDIR/hybrid-kv-XXXXXX")
java -Djava.io.tmpdir="$TMPDIR" -cp "$runtime_classpath" nodellm.core.HybridHeaderChecksKt "$hybrid_dir/header" | tee "$hybrid_dir/header.json"
mkdir "$hybrid_dir/api"
java -Djava.io.tmpdir="$TMPDIR" -cp "$runtime_classpath" nodellm.gateway.HybridApiChecksKt "$hybrid_dir/api" | tee "$hybrid_dir/api.json"
echo "Hybrid KV checks passed: portable GGUF header matrix and API/consumer contract"; rm -rf "$hybrid_dir"
bash tools/shutdown_checks.sh
bash tools/android_response_checks.sh
bash tools/android_tls_checks.sh
bash tools/android_key_storage_checks.sh
bash tools/android_model_storage_checks.sh
bash tools/android_thermal_checks.sh
bash tools/android_webview_checks.sh
source tools/check-web.sh
source tools/check-native.sh
bash tools/native-gguf-test.sh
python3 tools/source_limits.py
python3 -I -B tools/source_limits_checks.py
python3 -I -B tools/boundary_checks.py; python3 -I -B tools/boundary_checks_selfcheck.py
python3 -I -B tools/mcp_demo_server_checks.py
# Pre-publish: allowlist regression checks, then the scan over the committable tree (about 2 s; exits 1 on unallowed findings).
python3 -I -B tools/ci/prepublish_allow_checks.py
python3 -I -B tools/ci/prepublish_rules_checks.py
python3 -I -B tools/ci/gitignore_walk_checks.py
# APK path leak: the self-test always runs; each built APK is checked only when it exists (build with tools/build-android.sh).
python3 -I -B tools/apk_path_leak_check.py --self-test
for apk in android/app/build/outputs/apk/debug/app-debug.apk android/app/build/outputs/apk/release/app-release.apk; do
  if [ -f "$apk" ]; then python3 -I -B tools/apk_path_leak_check.py "$apk"; else echo "apk-path-leak: skipped $(basename "$apk"), not built"; fi
done
python3 -I -B tools/ci/prepublish_scan.py "$PWD" "$(mktemp "$TMPDIR/prepublish-scan-XXXXXX.md")"
python3 -I tools/app_backup_checks.py
python3 -I tools/app_backup_guard_checks.py
python3 -I tools/app-backup.py --self-test > /dev/null
python3 -I tools/backup_prune_checks.py
python3 -I tools/jni_checks.py
python3 -I tools/llama_pin_checks.py
python3 -I tools/phone-mem-sampler-checks.py
# Tool-choice evaluation: data contract, scoring, replay and the live client on a loopback fake endpoint (no model, no network).
python3 -I -B tools/tool_choice_eval.py --self-check
python3 tools/http_checks.py "$runtime_classpath"
python3 -B tools/mcp_wire_checks.py --classpath "$runtime_classpath"
