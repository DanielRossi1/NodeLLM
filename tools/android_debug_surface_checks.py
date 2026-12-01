"""Static host check: the master WebView is debuggable only in debuggable builds, and the release build is not.

Source-level only: the Android WebView and Gradle build do not run on the host.
"""
from pathlib import Path
import re
import sys

root = Path(__file__).resolve().parent.parent
surface = (root / 'android/app/src/main/java/nodellm/android/LocalWebSurface.kt').read_text()
gradle = (root / 'android/app/build.gradle.kts').read_text()
build = (root / 'tools/build-android.sh').read_text()
failures = []

if not re.search(r'WebView\.setWebContentsDebuggingEnabled\(\s*\(context\.applicationInfo\.flags and ApplicationInfo\.FLAG_DEBUGGABLE\)\s*!=\s*0\s*\)', surface):
    failures.append('LocalWebSurface must enable WebView debugging only from ApplicationInfo.FLAG_DEBUGGABLE')
if re.search(r'setWebContentsDebuggingEnabled\(\s*true\s*\)', surface):
    failures.append('WebView debugging must never be hard-coded to true')
release = re.search(r'getByName\("release"\)\s*\{(?P<body>[^}]*)\}', gradle)
if not release:
    failures.append('build.gradle.kts needs a release build type')
else:
    body = release.group('body')
    if not re.search(r'isDebuggable\s*=\s*false', body):
        failures.append('release build type must set isDebuggable = false')
    if re.search(r'signingConfigs\.getByName\("debug"\)', body):
        failures.append('release build type must not use the debug signing config')
    if not re.search(r'signingConfig\s*=\s*if\s*\(releaseSigningReady\)\s*signingConfigs\.getByName\("release"\)\s*else\s*null', body):
        failures.append('release build type must sign with signingConfigs "release" from env, or stay unsigned')
if not re.search(r'create\("release"\)\s*\{[^}]*System\.getenv\("KEYSTORE_PASSWORD"\)', gradle, re.S):
    failures.append('signingConfigs "release" must read its passwords from the environment')
if not re.search(r'allowUnsignedRelease\s*=\s*providers\.gradleProperty\("nodellm\.allowUnsignedRelease"\)', gradle):
    failures.append('release needs the -Pnodellm.allowUnsignedRelease=true opt-in flag')
if not re.search(r'if\s*\(releaseRequested\s*&&\s*!releaseSigningReady\s*&&\s*!allowUnsignedRelease\)\s*\{?\s*throw GradleException', gradle) and \
        not re.search(r'releaseRequested && !releaseSigningReady && !allowUnsignedRelease', gradle):
    failures.append('a release build without signing env must fail unless allowUnsignedRelease is set')
if re.search(r'isDebuggable\s*=\s*true', gradle) and 'release' in gradle:
    if re.search(r'getByName\("release"\)[^}]*isDebuggable\s*=\s*true', gradle, re.S):
        failures.append('release must not be debuggable')
if 'assembleDebug "$@"' not in build:
    failures.append('tools/build-android.sh must keep building the debug variant by default')

if failures:
    print('\n'.join(failures))
    sys.exit(1)
print('Android debug surface checks passed: WebView debugging follows FLAG_DEBUGGABLE, release is not debuggable, default build unchanged')
