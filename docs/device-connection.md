# Connect another device to NodeLLM

Implementation candidate: V18. Host/browser checks passed; Android installation,
real camera scanning and first-use trust on the installed node remain pending.

1. On the phone, open Administration → Client keys. Connect a device shows the
   current node addresses and its certificate SHA-256 fingerprint. Select the
   address for the network shared with the client.
2. On the client, scan the address QR or type it in the browser. The node uses
   its own certificate, so the browser may show a trust warning. Compare the
   certificate fingerprint shown by the browser with the one on the phone.
   Continue only if they match exactly. If certificate details are unavailable,
   do not bypass the warning. The web page cannot authenticate its own server.
3. Create a client key on the phone and copy the one-time secret. Show as QR
   code is optional and closed by default. Anyone who sees that code can use
   the key until it expires or is revoked; camera apps may retain scan history.
4. A key QR fills the browser's Sign in form. It sends no authentication until
   the user chooses Sign in or cancels back to previously saved access.
   Remember this device is unchecked for the new key. Signing in without it
   removes older saved access; Cancel keeps and restores the previous identity.

The key travels in a URL fragment, which is removed from the current browser
history entry before the app starts authentication. It is not part of the HTTP
request URL. If the browser prevents both supported ways of replacing that
entry, the app blocks sign-in and asks the user to close the tab and open the
address again without the code. This does not erase earlier camera history,
clipboard contents or independently saved links/screenshots.

Dismissing the one-time secret or leaving Client keys clears the displayed key
QR. Browser keys never grant the native master's administration privileges.
Existing revocation, expiry, owner isolation and explicit Remember rules apply.
The feature does not change certificate trust stores, server ports or OS settings.

Evidence: `build/onboarding-v18/validation.json`, `browser-auth/`,
`browser-layout/`, `history-fallback/` and the frozen208 independent QR matrices
in `test-fixtures/qr-matrices.json`. Local HTTPS browser fixtures use synthetic
keys; their trust settings do not validate the installed node's TLS identity.
