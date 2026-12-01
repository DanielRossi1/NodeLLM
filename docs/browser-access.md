# Remembered client access

The browser login offers **Remember this device**, unchecked on a new device.
After the node validates the API key, selecting it stores a versioned client
credential in this browser origin's localStorage. Closing and reopening the
browser can restore access using the same HTTPS address and port. Different
browser profiles or node addresses have separate storage.

The client checks `/api/session` before activating restored access. A401 response
removes the invalid saved key; expiry, suspension and revocation remain enforced
by the server on every authenticated request. Network failures preserve the
saved credential and show a reconnect/reload message. The application does not
pretend to be logged in while offline.

**Sign out**, with confirmation in Profile → Account, clears both memory and
this saved credential. It does not revoke the node's key for other devices and
does not clear the theme or server-side history. Other tabs using remembered
access are disconnected when their saved identity changes; they do not silently
adopt another identity. Late sign-in responses cannot undo logout or replace a
newer sign-in. Successful login without the checkbox clears older saved access.

No key is saved without explicit opt-in. The app does not encrypt browser
localStorage: use the option on a trusted device. If storage is unavailable,
login still works for the current page and a notice explains the limitation.
If the browser refuses to remove data, the UI asks the user to clear site data.
Private browsing and browser data cleanup may remove saved access.

## Native master and provider keys

The phone app uses its native channel and never stores a master login credential.
Its login persistence path is disabled and the checkbox is hidden. Saved browser
credentials cannot grant the master role or change server-side permissions.

Web search's **Setup required** is separate: the current adapter needs a
**Brave Search API key**, configured on the phone in Administration →
Configuration → Tools. This is a provider credential, not a NodeLLM client key.
The provider credential stays encrypted on the phone. A provider without an API
key remains a separate roadmap item; no live Brave search was tested without one.

## Validation

- `tools/remembered_access_checks.mjs`: opt-in/default, restore/logout, malformed
  data,401 cleanup, offline retention, blocked storage, captured identity races,
  cross-tab invalidation and native-origin exclusion.
- Host suite: `build/remember-access/check.log` PASS.
- APK: `build/remember-access/apk/app-debug.apk`, SHA-256
  `8db814dd6ac37b3b67f164549a3ed78a96bbea8cd665a6070ddec0299fb7ae88`.
  Build/lint0errors7known warnings, signature v2 and16 KiB alignment;134 matching
  web assets and14 native libraries unchanged from34db7b1c.
- Native: five pages/profile/model/presets unchanged, no remembered master access,
  checkbox hidden; `native/report.json` and `native/access-report.json`.
- Firefox157 real browser: `lan-final/browser/report.json` PASS, including
  memory-only default, opt-in, reload, full browser process restart, Sign out,
  invalid-key removal and existing chat/history/message-action regressions.
  `lan-final/lan-cleanup.log` confirms temporary client and data removal.
- Post-LAN comparison against the verified private backup passed:
  `native/preservation.log`; profile, active model and all presets unchanged,
  queue idle. Installed APK hash matches the artifact; summary `report.json`.

The first LAN harness used WebDriver's isolated module instance for its connected
check. It was corrected to inspect the real page realm using BiDi. Its temporary
client was removed before repeating the checks; no app change was needed for that
harness failure.

## QR handoff candidate V18

The new one-time-key QR pre-fills Sign in, clears its fragment from the current
history entry and leaves Remember unchecked. It pauses saved access restoration
until the user signs in or cancels. Cancel keeps/restores the old saved identity;
a failed fragment cleanup blocks both restore and submission. Ordinary remembered
access stays on its existing path. Host/browser/build checks passed; V18 has not
yet been installed. See [connection guide and limits](device-connection.md).
