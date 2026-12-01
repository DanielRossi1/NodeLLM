# Real HTTPS boundary verification

## Snapshot identity correction19 October2026

V22 binds the reported fingerprint to the TLS identity used by the server at
startup. Reading `/api/admin/node` no longer constructs a `TlsIdentity`.
The original getter could replace the stored certificate when the current IP
was absent from its SAN or it had expired. This was reproduced with the actual
TLS source, real EC certificates and an in-memory host KeyStore provider;
it is not evidence of Android Conscrypt behavior or an observed device mismatch.
The strict getter regression fails before the fix and passes after it, including
20 changed-address reads with zero KeyStore writes, absent server and replacement
server identity. Actual AndroidServer is compiled in the host fixture; Android
dependencies are stubbed. Evidence is retained in local, non-distributed reports.
V22 passes the Android build and combined host checks; legacy constructor
descriptors are preserved and exercised by independently compiled old API call
sites. Initial incompatible constructor evidence is retained separately.
Product/build report: `build/tls-snapshot-v22/validation.json`.

V22 is not installed. Previously built V21 and last verified installed V19 still
contain the conditional write. Do not call their node snapshot or maintenance
helpers unconditionally read-only. Earlier reports remain intact; absence of a
KeyStore write was not independently measured. Safe global-activity observation
before installation remains a separate prerequisite, not bypassed by this fix.
Address-change SAN guidance and actual Android/network lifecycle tests remain
open; no server restart or automatic certificate rotation was added.

`python3 tools/https-target-checks.py` tests the installed Android service through
its actual LAN listener. The phone must be unlocked, app visible and one ADB
target authorized. Claim the exclusive phone/test slot before running it.
Reports and a recoverable temporary-client receipt stay in `build/https-target/`.

The expected certificate fingerprint comes from `/api/admin/node` through the
native master channel. One credential-free TLS handshake retrieves the public
certificate; its SHA-256 must match before a client credential is sent. Following
requests use a pinned trust context with normal hostname and validity checking.
The receipt stores only the generated test user and client ID, never its secret.
A repeated run cleans only that receipt's UUID-scoped client before continuing;
finally it revokes/forgets the temporary key and compares the original client
registry and queue (excluding changing elapsed time). No inference is submitted,
and no profile, model, preset or TLS configuration is changed.

## Verified15 October2026

Installed APK remains b5bb167de7ffbceaeb028f927468b96fde78aee8ce61dbf963724d240bd42b12;
this work changes only tools/documentation, with no new build/install.
`build/https-target/report.json` PASS and `preservation.log` PASS:

- Fingerprint matches the native channel; hostname and certificate validity
  verified for the discovered LAN address. Default system trust rejects this
  private node certificate on this host. Negotiated TLSv1.2 was observed; other
  protocol versions/ciphers were not audited here.
- Missing/wrong key401; valid client remains USER with nativeMasterAccess=false.
- Host replacement/suffix/userinfo/missing-port values rejected403HOST_REJECTED.
- Cross-origin, null, HTTP scheme, suffix and trailing-slash Origin rejected403;
  exact origin allowed. Cross-origin OPTIONS also rejected.
- Forged master/role/user headers do not elevate the client. Global status,
  admin/node/queue/clients/models endpoints reject403NATIVE_MASTER_REQUIRED.
- Invalid JSON request and over-limit body rejected400 without admitting work;
  CSP disallows inline/eval, forbids framing; unknown filesystem path404.
- Temporary client removed, original registry/queue identical. Profile, loaded
  model and all presets match the private pre-test backup; idle queue.

The first harness assumed every JSON-typed HTTP error had a body, then failed on
an empty400 response to an oversized request. Its report is false and cleanup
passed, retained under `attempt-empty-body/`. The harness now tolerates an empty
error body; the final full run passes. No production change was needed.

This closes the specific P0 real-listener boundary check, not the whole security,
network lifecycle or release audit. Certificate rotation across address changes,
guided first-use trust, QR, TLS version policy and long background/network tests
remain separate roadmap work. No numerical baseline was captured.
