"""Host toolchain lookup for the check scripts: no machine-specific paths.

Order for every tool: explicit NODELLM_* variable, then the standard location of the runner or SDK
(ANDROID_HOME / ANDROID_SDK_ROOT, JAVA_HOME, PATH, GECKOWEBDRIVER), then the repository .tools default.
An explicit variable that points nowhere is an error; a missing default is reported by the caller.
"""
import os
import shutil
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PINS = ROOT / 'tools/ci/pins.env'
TOOLS = ROOT / '.tools'


class ToolchainError(RuntimeError):
    pass


def pinned(name: str) -> str:
    """Value of NAME in tools/ci/pins.env (the single source of external versions)."""
    for line in PINS.read_text(encoding='utf-8').splitlines():
        key, sep, value = line.partition('=')
        if sep and key == name:
            return value
    raise ToolchainError(f'{name} is not defined in {PINS.relative_to(ROOT)}')


def ndk_home(required: bool = True) -> Path | None:
    """The pinned NDK: NODELLM_NDK_HOME, else <sdk>/ndk/<pinned version> for the first SDK variable set, else .tools."""
    version = pinned('NDK_VERSION')
    explicit = os.environ.get('NODELLM_NDK_HOME')
    if explicit:
        if not (Path(explicit) / 'toolchains').is_dir():
            raise ToolchainError(f'NODELLM_NDK_HOME is not an NDK: {explicit}')
        return Path(explicit)
    sdks = [os.environ[k] for k in ('NODELLM_ANDROID_SDK', 'ANDROID_HOME', 'ANDROID_SDK_ROOT') if os.environ.get(k)]
    tried = [Path(sdk) / 'ndk' / version for sdk in sdks] + [TOOLS / 'android-sdk/ndk' / version]
    for candidate in tried:
        if (candidate / 'toolchains').is_dir():
            return candidate
    if required:
        searched = ', '.join(str(path) for path in tried)
        raise ToolchainError(f'NDK {version} not found. Set NODELLM_NDK_HOME or ANDROID_HOME. Searched: {searched}')
    return None


def ndk_tool(name: str, required: bool = True) -> Path | None:
    """A binary of the pinned NDK's Linux toolchain (for example llvm-nm)."""
    home = ndk_home(required)
    if home is None:
        return None
    path = home / 'toolchains/llvm/prebuilt/linux-x86_64/bin' / name
    if not path.is_file():
        raise ToolchainError(f'{name} not found in the NDK: {path}')
    return path


def java_tool(name: str) -> str:
    """A JDK binary: NODELLM_JAVA_HOME, JAVA_HOME, the repository JDK, then PATH."""
    for home in (os.environ.get('NODELLM_JAVA_HOME'), os.environ.get('JAVA_HOME'), str(TOOLS / 'jdk')):
        if home and (Path(home) / 'bin' / name).is_file():
            return str(Path(home) / 'bin' / name)
    found = shutil.which(name)
    if found:
        return found
    raise ToolchainError(f'{name} not found: set JAVA_HOME or NODELLM_JAVA_HOME, or provide .tools/jdk')


def geckodriver_path() -> Path:
    """geckodriver: repository .tools, then $GECKOWEBDRIVER (runner directory), then PATH."""
    candidates = [TOOLS / 'geckodriver/geckodriver']
    if os.environ.get('GECKOWEBDRIVER'):
        candidates.append(Path(os.environ['GECKOWEBDRIVER']) / 'geckodriver')
    for candidate in candidates:
        if candidate.is_file() and os.access(candidate, os.X_OK):
            return candidate
    found = shutil.which('geckodriver')
    if found:
        return Path(found)
    searched = ', '.join(str(path) for path in candidates)
    raise ToolchainError(f'geckodriver not found. Install it on PATH or set GECKOWEBDRIVER. Searched: {searched}, PATH')


def firefox_path() -> Path:
    found = shutil.which('firefox')
    if not found:
        raise ToolchainError('Firefox not found on PATH; the browser checks need it (headless).')
    return Path(found)
