"""Pinned Android SDK pieces (cmdline-tools, platform, build-tools, NDK) and Gradle for .tools.

Same versions as CI (tools/ci/pins.env). Every archive is checked against its pinned digest before extraction.
Fast path: an existing piece in .tools is kept and nothing is downloaded.
"""
import os
import shutil
import subprocess
from pathlib import Path

from downloads import download, extract


def _archive_name(url: str) -> str:
    return url.rsplit("/", 1)[1]


def sdk_ready(sdk: Path, pins: dict[str, str]) -> bool:
    return ((sdk / "platforms" / pins["ANDROID_PLATFORM"] / "android.jar").exists()
            and (sdk / "build-tools" / pins["ANDROID_BUILD_TOOLS"]).is_dir()
            and (sdk / "ndk" / pins["NDK_VERSION"] / "source.properties").exists())


def _fetch_cmdline_tools(tools: Path, sdk: Path, pins: dict[str, str]) -> Path:
    latest = sdk / "cmdline-tools" / "latest"
    if not (latest / "bin" / "sdkmanager").exists():
        url = pins["ANDROID_CMDLINE_TOOLS_URL"]
        archive = tools / "downloads" / _archive_name(url)
        download(url, archive, pins["ANDROID_CMDLINE_TOOLS_SHA256"])
        stage = tools / "cmdline-stage"
        shutil.rmtree(stage, ignore_errors=True)
        extract(archive, stage)
        shutil.rmtree(latest, ignore_errors=True)
        latest.parent.mkdir(parents=True, exist_ok=True)
        (stage / "cmdline-tools").rename(latest)
        shutil.rmtree(stage, ignore_errors=True)
    return latest / "bin" / "sdkmanager"


def install_android(tools: Path, pins: dict[str, str], dry: bool) -> None:
    sdk = tools / "android-sdk"
    if sdk_ready(sdk, pins):
        print("Android SDK pieces present: skipped", flush=True)
        return
    packages = [f"platforms;{pins['ANDROID_PLATFORM']}", f"build-tools;{pins['ANDROID_BUILD_TOOLS']}",
                f"ndk;{pins['NDK_VERSION']}"]
    if dry:
        print(f"[dry-run] would fetch cmdline-tools and install {' '.join(packages)} into {sdk}", flush=True)
        return
    sdkmanager = _fetch_cmdline_tools(tools, sdk, pins)
    env = {**os.environ, "JAVA_HOME": str(tools / "jdk"), "ANDROID_USER_HOME": str(tools / "android-user")}
    # Licenses are accepted non-interactively, as the CI workflow does with `yes`.
    accept = "y\n" * 64
    subprocess.run([str(sdkmanager), f"--sdk_root={sdk}", "--licenses"], input=accept, text=True, env=env, check=True)
    subprocess.run([str(sdkmanager), f"--sdk_root={sdk}", *packages], input=accept, text=True, env=env, check=True)


def install_gradle(tools: Path, pins: dict[str, str], dry: bool) -> None:
    gradle = tools / "gradle"
    if (gradle / "bin" / "gradle").exists():
        print("Gradle present: skipped", flush=True)
        return
    if dry:
        print(f"[dry-run] would install Gradle {pins['GRADLE_VERSION']} into {gradle}", flush=True)
        return
    archive = tools / "downloads" / _archive_name(pins["GRADLE_URL"])
    download(pins["GRADLE_URL"], archive, pins["GRADLE_SHA256"])
    stage = tools / "gradle-stage"
    shutil.rmtree(stage, ignore_errors=True)
    extract(archive, stage)
    shutil.rmtree(gradle, ignore_errors=True)
    (stage / f"gradle-{pins['GRADLE_VERSION']}").rename(gradle)
    shutil.rmtree(stage, ignore_errors=True)
