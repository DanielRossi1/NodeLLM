# Runtime dependency inventory

The initial inventory is `build/dependencies/inventory.json`, generated from
Gradle's resolved `debugRuntimeClasspath` and the actual candidate APK. It records
artifact/POM hashes, parent-POM license declarations, embedded license-text
locations, APK native-library hashes and exact matches of local upstream texts.
This is a packaging inventory, not a completed license/compliance audit.

## Initial measurement15 October2026

Candidate9d8eff31f76eb8aa26624eeec1c3c36717ffe5406aa19eb1ee95d12b0f19d9a6:
8 resolved runtime artifacts,14 native libraries,8 packaged legal-text files.
That APK was never installed; no product files changed for the initial inventory
and the last target-verified APK at that stage was b5bb. The later3f candidate
below supersedes it and is now phone-verified.

| Resolved component | Version | Local POM declaration | Embedded full text found in artifact |
| --- | --- | --- | --- |
| Gson |2.10.1|Apache-2.0|No matching license entry found|
| PdfBox Android |2.0.27.0|Apache Software License2.0|No matching license entry found|
| Bouncy Castle bcpkix/bcprov/bcutil |1.86|Bouncy Castle Licence|META-INF/LICENSE.md; exact text present in APK|
| Kotlin standard library |2.0.21|Apache License2.0|No matching license entry found|
| JetBrains annotations |13.0|Apache Software License2.0|No matching license entry found|
| NanoHTTPD |2.3.1|BSD3-Clause, inherited from local parent POM|LICENSE.txt in JAR; missing in initial APK, included by correction below|

Names in this table are declarations from the locally cached POMs; they do not
replace full texts/notices. The JSON records the exact POM path and SHA-256.
No web-based license identification or guessed compatibility claim was used.

The candidate includes exact local upstream texts for llama.cpp, QuickJS,
MicroPython and KaTeX, plus KaTeX-fonts, Bricolage-OFL and libc++ text assets.
Bouncy Castle's merged META-INF/LICENSE.md is also present. Component names,
versions and build tools still need a final distribution-facing notice review.

## Packaging correction15 October2026

Candidate `3f049ff0edeb828e4c64c0c6cce492efab3a5667fcfc3d3aa02e2de354a3c1fa`
includes exact, unedited source texts in `web/licenses/` and explicit plain-text
routes. NanoHTTPD2.3.1 comes from the resolved JAR's LICENSE.txt; nlohmann/json
comes from the selected llama.cpp source's licenses/LICENSE-jsonhpp. Their
SHA-256 values are respectively
`3825e0f8f684b3b89ecd56ea6b2faa2dda2b7a9c4127b2baf302d6d2b0cea765` and
`c0d068392ea65358b798b8c165103560f06e9e3b38c4ab4e2d8810a7b931af86`.
The native selection includes common/json.cpp and nlohmann/json.hpp; the main
llama.cpp license alone did not include this separate copyright notice.

`build/legal-packaging/inventory.json` records8 runtime artifacts,14so and10
legal-text entries. `--check-texts` fails if any enumerated upstream or embedded
runtime-artifact legal text is missing. The previous9d APK fails for exactly
these two texts (`negative-inventory.json`); the corrected candidate passes.
This check cannot prove completeness for components without embedded texts.

Full host regressions, HTTP delivery of all license text assets (exact bytes,
text/plain and nosniff), Android build/lint0errors7known warnings, app/test
signaturev2 and16KiB alignment PASS.141 web assets match sources and14 native
libraries are identical to b5bb. Evidence is in `build/legal-packaging/`.
The candidate also includes model-storage diagnostics. It was subsequently
installed after USB returned and a fresh verified private backup was captured.
Installed hash3f049ff0, isolated modelStorage instrumentation, English WebView
and Firefox157 LAN desktop/mobile regressions PASS. The actual browser receives
all8 web license assets with exact UTF-8 bytes, text/plain and nosniff. The first
runner failed for an unencoded + in libc++.txt; URL encoding was fixed only in
the runner and the final run passes. Initial failure/cleanup are retained.
Profile/model/all presets preserved, test clients/data removed, queue idle.
The previous9d inventory remains a negative control, not an installed APK.

## Concrete remaining gaps

- Review full Apache license texts and component notices for Gson, PdfBox,
  Kotlin and annotations, including sources/assets bundled inside PdfBox. Local
  POM URLs alone are not distribution notices or proof of full coverage.
- Review the selected native/vendor source attribution, generated MicroPython
  embed sources, toolchain licenses and model-specific licenses separately.
  Unsloth is reference-only; this inventory does not establish source reuse.

P0/P8 full-notice/release criteria remain open. Source excerpts or
merged/modified notices can differ byte-for-byte, so a failed exact match is a
review finding, not a legal conclusion about absence of all attribution.

## Reproduce offline

Use the same repository-contained environment as tools/build-android.sh.
Run Gradle with `--offline --project-dir android -I tools/runtime-inventory.init.gradle`
(using the absolute init-script path) and task `:app:writeRuntimeInventory`.
Then run `python3 tools/dependency-inventory.py --check-texts
--apk build/legal-packaging/apk/app-debug.apk --output build/legal-packaging/inventory.json`
(one command). Exit1 means a known text is missing; the report lists which.
All inputs/output paths must resolve inside this repository. Gradle resolves
already cached artifacts; the Python tool uses only local files and stdlib.
Reports commit via a partial file. The actual APK hash binds findings to the
artifact; rerun after dependency, packaging or source-selection changes.

## Nested PdfBox resource inventory17 October2026

`build/dependency-assets-review/inventory.json` records112 resources inside the
pinned cached PdfBox Android2.0.27.0 AAR, including their exact paths, sizes,
SHA-256 values and preserved header text. This is a read-only source inventory;
it neither runs the app nor inspects a newly built or installed APK.

The resources include94 Adobe redistribution headers, two Unicode data files
with terms-of-use references,14 AFM copyright headers, one Apache license
reference header and one font. These are descriptive header groups, not an automated
license determination. The bundled Liberation Sans font identifies itself as
version2.1.5; its embedded name records retain Google/Red Hat copyright and
identify SIL Open Font License1.1. Exact metadata is in the inventory.

The earlier filename-only legal-text check did not enumerate these embedded
resource headers. Their presence in the AAR improves the evidence for the
remaining PdfBox/vendor review; it does not establish completeness of the
release notices, APK preservation or license compatibility. No product asset,
dependency, native source, build configuration or historical report changed.

Pinned upstream notice inputs are now saved separately in
`build/dependency-assets-review/upstream/`, with exact commit/raw URL/SHA-256
manifest and a scope README. Gson2.10.1, PdfBox Android2.0.27.0 and Kotlin2.0.21
were resolved through their official repository tags. PdfBox's original
LICENSE.txt and NOTICE.txt include external-component attribution absent from
the earlier filename-only AAR scan. Kotlin's attribution index also identifies
vendor-derived common/JVM standard-library paths; their referenced texts were
captured for review. The compiler-scoped Kotlin NOTICE must not automatically
be presented as a standard-library distribution notice. None of these inputs
had been added to the product or verified in an APK at this input-only stage;
subsequent bounded packaging evidence is recorded below. The complete audit stays open.

`build/native-attribution-review/` adds a separate configured-source snapshot:
397 readable source entries from existing CMake dependency metadata, including
expanded unity inputs, generated MicroPython and QuickJS. The compile database
alone omitted app-target records found in DependInfo. SHA/header evidence includes
configured xxHash's BSD2-Clause header; this needs mapping to linked code and
release notices. No build or APK inspection was performed, and current source
hashes do not establish the inputs of historical binaries. Full coverage remains open.

## Bounded text packaging17 October2026

`build/license-notices/provenance.json` maps six unedited texts to the exact
official commit/URL/size/SHA already captured above: Gson LICENSE, PdfBox
LICENSE+NOTICE, Kotlin LICENSE+copyright header+Boost license. The Kotlin
compiler-distribution NOTICE is deliberately excluded from the stdlib entry.
The upstream attribution index maps GWT/Guava to the same Apache text and
MathJVM to Boost; this does not establish an exhaustive vendor audit.

Profile → Account now provides an expandable index of all15 distributed web
legal-text assets, without requiring sign-in. Host `tools/license_checks.mjs`
pins the six new texts, detects altered/truncated copies, and checks links and
route registration. It is included in the complete host suite. A negative
control against the earlier bf093d52 APK confirms those six files were absent.

Candidate388b9e5f0392cc755051daea2aaf970f6e1c4c12aab2158c5d820120ddbb98b4
contains all six exact texts,182 current web assets and10 skills. Its112 nested
PdfBox resource files match the pinned AAR byte-for-byte, preserving their
headers and font metadata. Its14 native libraries match the preceding bf093d52
candidate. Signature, ZIP16KiB alignment, Android build/lint0errors8warnings,
full host suite and real HTTP/browser text delivery PASS. Browser320/1024,
light/dark checks cover exact bytes, text/plain/nosniff, focus and44px links;
two screenshots were reviewed. Report: `build/license-notices/validation.json`.
The first report assembly failed because zipalign prints "succesful"; that
runner-only failure is preserved separately and the summary assertion corrected.

No installation or phone-data mutation was performed: NodeLLM was not foreground
at the last read-only preflight. This is evidence of selected text packaging and
resource preservation, not complete distribution compliance. Annotations,
Bouncy Castle notice discoverability, vendor-derived code/font attribution,
toolchain licenses and compatibility review remain open; existing Bouncy Castle
META-INF text packaging is distinct from the new web index.


## Bouncy Castle notice access17 October2026

Profile now links the identical MIT text from all three resolved1.86 JARs
(bcpkix, bcprov, bcutil). The1171-byte source SHA-256 is
`0e01f1549c9022f406392ac2947d32223b7c2e977d21ea2f8c182fdeb4dae5fd`;
`build/bouncycastle-notice/provenance.json` records each artifact hash and entry.
The prior cf9ecd71 APK already contains their concatenated original notices in
META-INF/LICENSE.md; its missing web text is the negative control. Gradle
packaging and dependency versions are unchanged; the Profile index has16links.

Focused checks, host compilation, HTTP exact text/plain/nosniff delivery and
Firefox320/1024 light/dark PASS; two screenshots reviewed. The58-second Android
build succeeded, but its APK was not preserved before subsequent
builds, so this report makes no artifact-hash or installed-target claim.
Report: `build/bouncycastle-notice/validation.json`. Original runner/environment
failures are retained. Complete vendor/font/annotations/toolchain coverage and
compatibility remain open. Build/phone ownership in that report was historical.

18 October: the pending artifact identity is now verified on installed V11,
SHA-256 `e6e43c6297377dbd93d8117b09b0cb1b2f6bcdd229c3a46cc279cdfab477669b`.
`build/bouncycastle-notice/installed-v11.json` binds the1171-byte asset above
to that APK, a fresh on-device APK hash, the installed WebView Profile index
and exact public HTTPS delivery with a pinned certificate and nosniff.
The original validation remains unchanged; this closes only that notice's
installed-artifact check, not the remaining complete audit or compatibility.

## OpenCL GPU backend (3 December 2026)

| Component | Version | License | Use |
| --- | --- | --- | --- |
| Khronos OpenCL-Headers | v2025.07.22, SHA-256 `98f0a3ea26b4aec051e533cb1750db2998ab8e82eda97269ed6efe66ec94a240` | Apache-2.0 | compile-time declarations for `libggml-opencl.so` |
| Khronos OpenCL-ICD-Loader | v2025.07.22, SHA-256 `dff7a0b11ad5b63a669358e3476e3dc889a4a361674e5b69b267b944d0794142` | Apache-2.0 | built only as the link stub `libOpenCL.so` (`build/opencl-icd`); **never packaged** |

- Pins live in `tools/ci/pins.env`; `tools/fetch-opencl.py` (called by `tools/build-native.sh`) downloads them into
  `.tools/archives` after a checksum check and extracts them to `.tools/opencl`.
- The APK adds `libggml-opencl.so` (llama.cpp, MIT) and declares `<uses-native-library android:name="libOpenCL.so"
  android:required="false"/>`: the phone's own vendor driver answers at run time, and a phone without it keeps
  running on the CPU.
- The Apache-2.0 text of the headers is `web/licenses/opencl-headers.txt` (linked from the Profile license index).
  No GPL component is involved.
