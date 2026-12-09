# Shutdown source regression on JVM

`tools/shutdown_checks.sh` compiles the actual Android `NodeShutdown.kt` with
small Android/NodeRuntime stubs. A package-local Thread stand-in injects
construction/start failures without exhausting host resources. KillProcess only
records a call; it never kills the host or a phone process.

Four fresh JVMs check duplicate Stop requests, a throwing UI exit callback,
and the ability to submit another explicit Stop after thread construction or
start fails. The component-close counts are assertions, including one close of the browser
sessions (the stand-in mirrors `BrowserSessions: AutoCloseable`). These are focused host
regressions, not Android service lifecycle, resource exhaustion, real shutdown
or background performance tests. The stubs are not packaged in the APK.
