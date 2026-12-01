"""Refuse `am instrument` while the NodeLLM app is in front and awake, unless the operator explicitly allows the interruption.

Instrumentation force-stops the app under test, which ends any chat, download or node service the user is using.
Read-only: only dumpsys is queried; nothing is launched, stopped or changed on the device.
"""
import re
import subprocess

APP_PACKAGE = "nodellm.android"
FOCUS = re.compile(r"mCurrentFocus=.*?\s([\w.]+)/")
AWAKE = re.compile(r"mWakefulness=(\w+)")


def foreground_package(adb: list[str]) -> str | None:
    """Package of the window that has input focus, or None when it cannot be read."""
    window = subprocess.run(adb + ["shell", "dumpsys", "window"], capture_output=True, text=True, timeout=30).stdout
    match = FOCUS.search(window)
    return match.group(1) if match else None


def screen_awake(adb: list[str]) -> bool:
    """True when the device reports Awake; an unreadable power state counts as awake, so the guard fails safe."""
    power = subprocess.run(adb + ["shell", "dumpsys", "power"], capture_output=True, text=True, timeout=30).stdout
    match = AWAKE.search(power)
    return match is None or match.group(1) == "Awake"


def refuse_if_interactive(adb: list[str], allow_interrupt: bool) -> str:
    """Raises SystemExit when the app is in front and awake; returns a short status line otherwise."""
    focused = foreground_package(adb)
    if focused != APP_PACKAGE or not screen_awake(adb):
        return f"Instrumentation check: {APP_PACKAGE} is not in front of an awake screen (focus: {focused or 'unknown'})."
    if not allow_interrupt:
        raise SystemExit(
            f"{APP_PACKAGE} is in front of an awake screen. `am instrument` force-stops the app: the running chat, "
            "download or node service would be interrupted. Close the app or rerun with --allow-interrupt.")
    return f"Instrumentation proceeds with --allow-interrupt: {APP_PACKAGE} will be force-stopped."
