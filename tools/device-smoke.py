"""Install debug APKs and exercise Android user APIs plus an isolated CPU fixture."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
from eval.idle import require_idle
from instrument_guard import refuse_if_interactive

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = "nodellm.android"
REPOSITORY_ADB = ROOT / ".tools/android-sdk/platform-tools/adb"
ADB = str(REPOSITORY_ADB) if REPOSITORY_ADB.is_file() else "adb"


def collect_ui(adb, report, directory):
    captures = [report.get("visibleUi", {})]
    captures.extend(theme.get("visibleUi", {}) for theme in report.get("webView", {}).get("palette", {}).values())
    captures.extend(report.get("webView", {}).get("pages", {}).get("captures", {}).values())
    captures.extend(report.get("webView", {}).get("tools", {}).get("captures", {}).values())
    for capture in captures:
        path = capture.get("screenshot")
        if path not in {"smoke/ui.png", "smoke/ui-light.png", "smoke/ui-dark.png", "smoke/ui-models.png", "smoke/ui-profile.png", "smoke/ui-node.png", "smoke/ui-settings.png", "smoke/ui-server.png", "smoke/ui-server-priority.png", "smoke/ui-tools.png", "smoke/ui-code.png", "smoke/ui-history.png", "smoke/ui-queue.png", "smoke/ui-clients.png"}:
            continue
        image = subprocess.check_output(adb + ["exec-out", "run-as", PACKAGE, "cat", "files/" + path], timeout=30)
        if not image.startswith(b"\x89PNG\r\n\x1a\n"):
            raise SystemExit("Device UI screenshot is not a PNG")
        temporary = directory / (Path(path).name + ".partial")
        temporary.write_bytes(image)
        temporary.replace(directory / Path(path).name)


def main():
    temporary_directory = ROOT / "build/tmp"
    temporary_directory.mkdir(parents=True, exist_ok=True)
    os.environ["TMPDIR"] = str(temporary_directory)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", help="ADB device; automatically selected when exactly one is connected")
    parser.add_argument("--model", type=Path, help="Optional GGUF with a matching manifest.json")
    parser.add_argument("--ui", action="store_true", help="Also launch activity/service; phone must be manually unlocked")
    parser.add_argument("--rolling", action="store_true", help="Verify exact rolling context on the small Hub fixture")
    parser.add_argument("--python-tools",action="store_true",help="Verify a real model Python tool call and its result")
    parser.add_argument("--numerical", action="store_true", help="Compare to the pre-change sampling baseline on this device")
    parser.add_argument("--hub", action="store_true", help="Download, verify and load a small real Hub GGUF on the phone")
    parser.add_argument("--benchmark", action="store_true", help="Measure fixed real-model prompts after two warmups")
    parser.add_argument("--allow-interrupt", action="store_true",
                        help="Allow am instrument to force-stop NodeLLM even when the app is in front of an awake screen")
    parser.add_argument("--report-dir", type=Path, default=Path("build/device-smoke"))
    parser.add_argument("--apk-dir", type=Path, help="Repository directory with app-debug.apk and app-debug-androidTest.apk")
    args = parser.parse_args()
    directory = args.report_dir.resolve()
    if not directory.is_relative_to(ROOT):
        parser.error("Reports must stay inside this repository")
    if args.benchmark and not args.model:
        parser.error("--benchmark requires --model")
    devices = subprocess.check_output([ADB, "devices"], text=True).splitlines()[1:]
    available = [line.split()[0] for line in devices if len(line.split()) >= 2 and line.split()[1] == "device"]
    if args.serial:
        if args.serial not in available:
            raise SystemExit("Selected ADB device is not connected and authorized")
        serial = args.serial
    elif len(available) == 1:
        serial = available[0]
    else:
        raise SystemExit("Connect one authorized device or specify --serial")
    adb = [ADB, "-s", serial]

    def run(*command, **kwargs):
        return subprocess.run(adb + list(command), check=True, timeout=600, **kwargs)

    model = args.model.resolve() if args.model else None
    manifest = None
    if model:
        manifest = json.loads(model.with_name("manifest.json").read_text())
        with model.open("rb") as stream:
            checksum = hashlib.file_digest(stream, "sha256").hexdigest()
        if manifest["file"] != model.name or manifest["sha256"] != checksum:
            raise SystemExit("Model checksum or manifest filename mismatch")
    app_apk = ROOT / "android/app/build/outputs/apk/debug/app-debug.apk"
    test_apk = ROOT / "android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
    if args.apk_dir:
        apk_directory = args.apk_dir.resolve()
        if not apk_directory.is_relative_to(ROOT):
            parser.error("APKs must stay inside this repository")
        app_apk, test_apk = apk_directory / "app-debug.apk", apk_directory / "app-debug-androidTest.apk"
    require_idle(adb)
    run("install", "-r", str(app_apk))
    require_idle(adb)
    run("install", "-r", str(test_apk))
    # Only app-private test data; production model preferences and master credentials are untouched.
    run("shell", "run-as", PACKAGE, "mkdir", "-p", "files/smoke")
    run("shell", "run-as", PACKAGE, "rm", "-f", "files/smoke/report.json")
    if model:
        with model.open("rb") as stream:
            run("shell", "run-as", PACKAGE, "sh", "-c", "'cat > files/smoke/model.gguf'", stdin=stream)
        target_digest = run("shell", "run-as", PACKAGE, "sha256sum", "files/smoke/model.gguf",
                            capture_output=True, text=True).stdout.split()[0]
        if target_digest != manifest["sha256"]:
            raise SystemExit("On-device model checksum mismatch")
    command = ["shell", "am", "instrument", "-w"]
    if args.ui:
        command += ["-e", "ui", "true"]
    if args.rolling:
        command += ["-e", "rolling", "true"]
    if args.python_tools:
        command += ["-e","pythonTools","true"]
    if args.numerical:
        command += ["-e", "numerical", "true"]
    if args.hub:
        command += ["-e", "hub", "true"]
    if args.benchmark:
        command += ["-e", "benchmark", "true"]
    if model:
        command += ["-e", "model", "smoke/model.gguf"]
    require_idle(adb)
    print(refuse_if_interactive(adb, args.allow_interrupt))
    instrument = run(*command, PACKAGE + ".test/nodellm.android.SmokeInstrumentation", capture_output=True, text=True)
    print(instrument.stdout)
    result = run("exec-out", "run-as", PACKAGE, "cat", "files/smoke/report.json", capture_output=True, text=True)
    try:
        report = json.loads(result.stdout)
    except json.JSONDecodeError:
        report = {"passed": False, "error": "Instrumentation produced no JSON report",
                  "instrumentation": instrument.stdout, "diagnostics": result.stderr}
    report["model"] = manifest
    report["device"] = {}
    for name in ("ro.product.model", "ro.product.cpu.abilist", "ro.build.version.release", "ro.build.version.sdk"):
        report["device"][name] = run("shell", "getprop", name, capture_output=True, text=True).stdout.strip()
    directory.mkdir(parents=True, exist_ok=True)
    collect_ui(adb, report, directory)
    temporary = directory / "report.json.partial"
    temporary.write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n")
    temporary.replace(directory / "report.json")
    print(f"Device smoke report: {directory / 'report.json'}")
    if not report.get("passed"):
        raise SystemExit("Android smoke failed; inspect the report")


if __name__ == "__main__":
    main()
