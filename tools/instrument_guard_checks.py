"""Regression (22 November): `am instrument` must not force-stop NodeLLM while it is in front of an awake screen."""
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import instrument_guard as guard


def fake_adb(focus: str, wakefulness: str) -> list[str]:
    # Stands in for `adb -s <serial>`: the trailing `shell dumpsys <service>` arguments select the canned output.
    script = ("import sys;service=sys.argv[-1];"
              f"print('mCurrentFocus=Window{{1 u0 {focus}}}' if service=='window' else 'mWakefulness={wakefulness}')")
    return [sys.executable, "-c", script, "--"]


def refused(adb):
    try:
        guard.refuse_if_interactive(adb, allow_interrupt=False)
    except SystemExit as error:
        return "force-stop" in str(error) or "--allow-interrupt" in str(error)
    return False


assert refused(fake_adb("nodellm.android/nodellm.android.MainActivity", "Awake")), "front and awake must refuse"
assert not refused(fake_adb("com.example.other/Main", "Awake")), "another app in front may proceed"
assert not refused(fake_adb("nodellm.android/x", "Asleep")), "a sleeping screen may proceed"
assert refused(fake_adb("nodellm.android/x", "")), "an unreadable power state fails safe"
allowed = guard.refuse_if_interactive(fake_adb("nodellm.android/x", "Awake"), allow_interrupt=True)
assert "--allow-interrupt" in allowed, allowed
print("Instrument guard checks passed: refuses while NodeLLM is in front and awake unless --allow-interrupt")
