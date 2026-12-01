# Status by hardware

User request15 October: battery icon with Celsius below, CPU cores as squares,
resources grouped by device component. Same Resources/Queue switch and native
master boundary; queue behavior and server port configuration stay in their places.

Tokens: mineral #eff4f1,
cream #fffdf6, ink #173330, spruce #00645b, copper #984321, lime #485b1b,
with existing dark equivalents. Bricolage headings; system-font tabular readings.
Left aligned section headings. One square battery instrument and a matrix of
square CPU cells give the page its character; memory/storage use quiet bars,
service addresses stay compact below. No new page, oversized totals or repeated
rows for the same metric. Squares are informational, not clickable buttons.

```
Resources | Queue
Battery              CPU
[ battery icon ]     App CPU %       logical count
[     32 °C    ]     [0][1][2][3]  real core IDs/clocks
[      80%     ]     [4][5][6][7]
Memory               Storage
available / total    free / total
app resident         shared volume
Other sensors (expandable) / Service and server
```

Review against brief: replaced the generic equal-size metric card grid with
component-specific treatments. Only battery and cores are square, as requested;
no invented heatmap, load per core or temperature thresholds. Unreadable clocks,
online flags and sensors are unavailable. Actual core IDs come from sysfs discovery,
not a hard-coded count. Clocks can share a hardware frequency policy; they do
not measure independent per-core utilization. Android's logical count is shown separately if discovery
is unavailable. App CPU is the existing process metric, not system/core utilization.

Battery temperature uses the available battery sensor with explicit null handling.
CPU hardware temperature stays beside CPU; other thermal readings remain reachable
without repeating battery/CPU. Poll updates preserve core nodes, expanded sensor
state and focus. Layout must fit320px and desktop, both themes; status remains
native-only and browser/API clients must continue receiving403.

## Verified15 October22:43

APK95bbf5e9424c135098d4087364ba4100a1d2c70053386ae9b8f233fb2e767b1a
installed and hash verified. Fixture-based CPU discovery/online/clock fallback
and invalid/missing values PASS; full host/HTTP suite and targeted final UI
checks PASS. App CPU is normalized process time; app resident memory is RSS,
storage totals refer to the shared app volume, not model-buffer memory.

Android app UID exposes eight real core IDs/clocks. Native WebView screenshots
at320/390/1024px in both themes PASS, square cells and no horizontal overflow,
stable core nodes and open sensor panel across polling. A separate DOM-only
missing-reading fixture also fits320px. No new physical touch/rotation proof.
Final review removed repeated clock captions, aligned the CPU summary with
its matrix and made the expandable sensors visible as such. Available/free
meters match their labels; there are no arbitrary warning thresholds.

Build/lint0errors7known/signatures/ZIP+ELF16KiB PASS,147 matching assets,
14 native libraries unchanged from23a7d7f2; no numerical pipeline/baseline change.
Firefox LAN denies Status/admin403; chat/Continue/observed RAM/history search,
rename/menu/math/activity/remembered access and browser restart PASS.
Profile/active model/all presets and exact saved preset/library bytes preserved;
original theme restored and temporary client/data/browser removed, queue idle.
Evidence: build/status-hardware/report.json,final.json,ui/report.json and lan-release.
